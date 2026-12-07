package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.AbstractCollection;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.Dataset;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.stream.ByteIteratorEx;
import com.landawn.abacus.util.stream.CharIteratorEx;
import com.landawn.abacus.util.stream.DoubleIteratorEx;
import com.landawn.abacus.util.stream.FloatIteratorEx;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.LongIteratorEx;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.ShortIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Unit tests for the fresh line-by-line review bug fixes, performance optimizations, and memory optimizations
 * across all classes in {@code com.landawn.abacus.matrix}.
 */
class FreshDeepReviewFixesTest extends MatrixTestSupport {

    @SuppressWarnings("unchecked")
    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        final Object[] result = new Object[1];
        Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
        return (T) result[0];
    }

    private static com.sun.management.ThreadMXBean allocationBeanOrNull() {
        final java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();

        if (bean instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported() && sun.isThreadAllocatedMemoryEnabled()) {
            return sun;
        }

        return null;
    }

    private static long allocatedBytes(final com.sun.management.ThreadMXBean threads, final Runnable action) {
        final long before = threads.getCurrentThreadAllocatedBytes();
        action.run();
        return threads.getCurrentThreadAllocatedBytes() - before;
    }

    private static boolean retains(final Object root, final Object target) throws IllegalAccessException {
        final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        final ArrayDeque<Object> pending = new ArrayDeque<>();
        pending.add(root);

        while (!pending.isEmpty()) {
            final Object value = pending.removeFirst();

            if (value == target) {
                return true;
            }

            if (!seen.add(value)) {
                continue;
            }

            if (value instanceof Object[] arr) {
                for (final Object element : arr) {
                    if (element != null) {
                        pending.add(element);
                    }
                }
                continue;
            }

            if (!value.getClass().getName().startsWith("com.landawn.")) {
                continue;
            }

            for (Class<?> type = value.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                for (final Field field : type.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive() && field.trySetAccessible()) {
                        final Object child = field.get(value);

                        if (child != null) {
                            pending.add(child);
                        }
                    }
                }
            }
        }

        return false;
    }

    // ---- 1. AbstractMatrix fixes & optimizations ----

    @Test
    @SuppressWarnings("unchecked")
    void pointStreamsCheckOverflowBeforeNullAndRejectIncompatibleTargetBeforeAllocating() throws Exception {
        final Method rowMajorPointStream = AbstractMatrix.class.getDeclaredMethod("rowMajorPointStream", int.class, int.class, int.class);
        rowMajorPointStream.setAccessible(true);
        final Method columnMajorPointStream = AbstractMatrix.class.getDeclaredMethod("columnMajorPointStream", int.class, int.class, int.class);
        columnMajorPointStream.setAccessible(true);

        // 50_000 * 50_000 = 2_500_000_000 > Integer.MAX_VALUE with zero backing storage.
        final ObjIteratorEx<Point> hugeRowMajor = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 50_000, 50_000)).iterator();
        final ObjIteratorEx<Point> hugeColMajor = (ObjIteratorEx<Point>) ((Stream<Point>) columnMajorPointStream.invoke(null, 0, 50_000, 50_000)).iterator();

        // State before argument, as the throws clauses order them (and as Matrices.mapIndices does): a remainder too large
        // for an array is reported even for a null destination.
        assertThrows(IllegalStateException.class, () -> hugeRowMajor.toArray((Point[]) null));
        assertThrows(IllegalStateException.class, () -> hugeColMajor.toArray((Point[]) null));
        assertThrows(IllegalStateException.class, () -> hugeRowMajor.toArray(new Point[0]));
        assertThrows(IllegalStateException.class, () -> hugeColMajor.toArray(new Point[0]));

        // A null destination for a representable remainder is still a NullPointerException, consuming nothing.
        final ObjIteratorEx<Point> tiny = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 2, 2)).iterator();
        assertThrows(NullPointerException.class, () -> tiny.toArray((Point[]) null));
        assertEquals(Point.of(0, 0), tiny.next());

        // Matrices.mapIndices, the other lazy object stream that can exceed an array without backing storage, agrees.
        // (Matrix<T> and BooleanMatrix streams use the same order, but no test heap holds a matrix that large.)
        assertThrows(IllegalStateException.class,
                () -> ((ObjIteratorEx<Integer>) Matrices.mapIndices(50_000, 50_000, (i, j) -> i, false).iterator()).toArray((Integer[]) null));

        // Incompatible component type must throw ArrayStoreException without consuming elements or allocating len elements.
        final ObjIteratorEx<Point> rowMajor = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 1000, 1000)).iterator();
        final ObjIteratorEx<Point> colMajor = (ObjIteratorEx<Point>) ((Stream<Point>) columnMajorPointStream.invoke(null, 0, 1000, 1000)).iterator();
        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        if (threads != null) {
            // Warm up exception path.
            final ObjIteratorEx<Point> warmup = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 2, 2)).iterator();
            assertThrows(ArrayStoreException.class, () -> warmup.toArray(new String[0]));
            final long rowAlloc = allocatedBytes(threads, () -> assertThrows(ArrayStoreException.class, () -> rowMajor.toArray(new String[0])));
            final long colAlloc = allocatedBytes(threads, () -> assertThrows(ArrayStoreException.class, () -> colMajor.toArray(new String[0])));
            assertTrue(rowAlloc < 65_536, "rowMajorPointStream allocated too much before ArrayStoreException: " + rowAlloc);
            assertTrue(colAlloc < 65_536, "columnMajorPointStream allocated too much before ArrayStoreException: " + colAlloc);
        } else {
            assertThrows(ArrayStoreException.class, () -> rowMajor.toArray(new String[0]));
            assertThrows(ArrayStoreException.class, () -> colMajor.toArray(new String[0]));
        }

        // Iterators remain unconsumed after ArrayStoreException.
        assertEquals(Point.of(0, 0), rowMajor.next());
        assertEquals(Point.of(0, 0), colMajor.next());
        assertEquals(1_000_000L - 1, rowMajor.count());
        assertEquals(1_000_000L - 1, colMajor.count());

        // Normal toArray(Point[]) after partial advance and exact exhaustion.
        final ObjIteratorEx<Point> small = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 1, 3, 2)).iterator();
        small.advance(1);
        final Point[] oversized = new Point[5];
        Arrays.fill(oversized, Point.of(9, 9));
        assertSame(oversized, small.toArray(oversized));
        assertEquals(Point.of(1, 1), oversized[0]);
        assertEquals(Point.of(2, 0), oversized[1]);
        assertEquals(Point.of(2, 1), oversized[2]);
        assertNull(oversized[3]);
        assertEquals(Point.of(9, 9), oversized[4]);
        assertFalse(small.hasNext());
    }

    @Test
    void emptyRowsHashCodeMatchesArraysDeepHashCodeAcrossAllEightPrimitiveMatrices() {
        for (final int rows : new int[] { 0, 1, 2, 3, 7, 15, 16, 31, 32, 100, 1024, 50_000 }) {
            final int expected = Arrays.deepHashCode(new int[rows][0]);
            assertEquals(expected, AbstractMatrix.emptyRowsHashCode(rows), "rows=" + rows);
        }

        for (final int rows : new int[] { 0, 1, 2, 5, 33, 257 }) {
            final int expected = Arrays.deepHashCode(new int[rows][0]);
            assertEquals(expected, BooleanMatrix.wrap(new boolean[rows][0]).hashCode());
            assertEquals(expected, ByteMatrix.wrap(new byte[rows][0]).hashCode());
            assertEquals(expected, CharMatrix.wrap(new char[rows][0]).hashCode());
            assertEquals(expected, ShortMatrix.wrap(new short[rows][0]).hashCode());
            assertEquals(expected, IntMatrix.wrap(new int[rows][0]).hashCode());
            assertEquals(expected, LongMatrix.wrap(new long[rows][0]).hashCode());
            assertEquals(expected, FloatMatrix.wrap(new float[rows][0]).hashCode());
            assertEquals(expected, DoubleMatrix.wrap(new double[rows][0]).hashCode());
        }
    }

    @Test
    void forEachIndicesBlockParallelCoversAllShapesExactlyOnceAcrossAllFourOverloads() {
        for (final int[] shape : new int[][] { { 2_000, 3 }, { 3, 2_000 }, { 40, 40 }, { 1, 500 }, { 500, 1 } }) {
            final int rows = shape[0];
            final int cols = shape[1];
            final IntMatrix matrix = IntMatrix.empty().resize(rows, cols);

            final AtomicIntegerArray counts1 = new AtomicIntegerArray(rows * cols);
            final AtomicIntegerArray counts2 = new AtomicIntegerArray(rows * cols);
            final AtomicIntegerArray counts3 = new AtomicIntegerArray(rows * cols);
            final AtomicIntegerArray counts4 = new AtomicIntegerArray(rows * cols);

            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                matrix.forEachIndices((i, j) -> counts1.incrementAndGet(i * cols + j));
                matrix.forEachIndices(0, rows, 0, cols, (i, j) -> counts2.incrementAndGet(i * cols + j));
                matrix.forEachIndices((i, j, m) -> {
                    assertSame(matrix, m);
                    counts3.incrementAndGet(i * cols + j);
                });
                matrix.forEachIndices(0, rows, 0, cols, (i, j, m) -> {
                    assertSame(matrix, m);
                    counts4.incrementAndGet(i * cols + j);
                });
            });

            for (int idx = 0; idx < rows * cols; idx++) {
                assertEquals(1, counts1.get(idx));
                assertEquals(1, counts2.get(idx));
                assertEquals(1, counts3.get(idx));
                assertEquals(1, counts4.get(idx));
            }
        }
    }

    @Test
    void adjacentPointsHandleOneByOneCornersEdgesAndInteriorWithoutListOverhead() {
        final IntMatrix oneByOne = IntMatrix.wrap(new int[][] { { 1 } });
        assertEquals(List.of(), oneByOne.adjacent4Points(0, 0).toList());
        assertEquals(List.of(), oneByOne.adjacent8Points(0, 0).toList());

        final IntMatrix threeByThree = IntMatrix.wrap(new int[3][3]);
        assertEquals(List.of(Point.of(0, 1), Point.of(1, 0)), threeByThree.adjacent4Points(0, 0).toList());
        assertEquals(List.of(Point.of(0, 1), Point.of(1, 1), Point.of(1, 0)), threeByThree.adjacent8Points(0, 0).toList());
        assertEquals(List.of(Point.of(0, 1), Point.of(1, 2), Point.of(2, 1), Point.of(1, 0)), threeByThree.adjacent4Points(1, 1).toList());
        assertEquals(8, threeByThree.adjacent8Points(1, 1).count());
    }

    @Test
    void snapshotRowsIfBackingRowsSmallAndLargePathsMatchAndPreservePrefixSharing() {
        for (final int rowCount : new int[] { 2, 4, 16, 17, 32 }) {
            final int[][] data = new int[rowCount][3];
            for (int i = 0; i < rowCount; i++) {
                data[i][0] = i * 10;
                data[i][1] = i * 10 + 1;
                data[i][2] = i * 10 + 2;
            }
            final IntMatrix matrix = IntMatrix.wrap(data);
            final int[] shared = matrix.rowView(1);
            final int[][] source = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                source[i] = i % 3 == 0 ? shared : (i % 3 == 1 ? new int[] { 99, 98, 97 } : null);
            }
            final int[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 0, 1);
            assertNotSame(source, snapshot);
            assertNotSame(shared, snapshot[0]);
            assertArrayEquals(new int[] { 10, 11 }, snapshot[0]);
            if (rowCount > 3) {
                assertSame(snapshot[0], snapshot[3]);
            }
            assertSame(source[1], snapshot[1]);
            if (rowCount > 2) {
                assertNull(snapshot[2]);
            }
        }
    }

    // ---- 2. Matrices fixes & optimizations ----

    @Test
    void isSameShapeHandlesEmptyIteratorDespiteNonEmptySize() {
        final Collection<IntMatrix> drifting = new AbstractCollection<>() {
            @Override
            public int size() {
                return 1;
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public Iterator<IntMatrix> iterator() {
                return Collections.emptyIterator();
            }
        };

        assertTrue(Matrices.isSameShape(drifting));
    }

    @Test
    @SuppressWarnings("unchecked")
    void fiveArgZipValidatesInputElementTypeDimensionBeforeTargetElementTypeAndSkipsEmptyIntermediateAllocation() {
        final Class<Object> excessive255D = (Class<Object>) Array.newInstance(Object.class, new int[255]).getClass();
        final Class<Object> voidAsObject = (Class<Object>) (Class<?>) void.class;
        final List<Matrix<Object>> emptyList = List.of(Matrix.empty(Object.class));

        // Signature order: inputElementType (param 4) must be rejected BEFORE targetElementType (param 5 == void.class / null).
        final IllegalArgumentException ex1 = assertThrows(IllegalArgumentException.class,
                () -> Matrices.<Object, Object, RuntimeException> zip(emptyList, arr -> "x", false, excessive255D, voidAsObject));
        assertTrue(ex1.getMessage() == null || !ex1.getMessage().contains("void"),
                "Expected inputElementType dimension failure before void.class: " + ex1.getMessage());

        final IllegalArgumentException ex2 = assertThrows(IllegalArgumentException.class,
                () -> Matrices.<Object, Object, RuntimeException> zip(emptyList, arr -> "x", false, excessive255D, (Class<Object>) null));
        assertTrue(ex2.getMessage() == null || !ex2.getMessage().contains("targetElementType"),
                "Expected inputElementType dimension failure before null target: " + ex2.getMessage());

        // Empty matrices must not allocate the callback template (a 50,000-reference String[]) and must preserve degenerate
        // shapes. The input snapshot is the only array of that size the call may allocate.
        final List<Matrix<String>> manyZeroByThree = Collections.nCopies(50_000, Matrix.empty(String.class, 3));
        final Matrix<Integer> zippedEmpty = Matrices.zip(manyZeroByThree, arr -> arr.length, false, String.class, Integer.class);
        assertEquals(0, zippedEmpty.rowCount());
        assertEquals(3, zippedEmpty.columnCount());
        assertEquals(Integer.class, zippedEmpty.elementType());

        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        if (threads != null) {
            manyZeroByThree.toArray(new Matrix[0]); // warm up
            final long refs = allocatedBytes(threads, () -> manyZeroByThree.toArray(new Matrix[0]));
            final long zipBytes = allocatedBytes(threads,
                    () -> Matrices.zip(manyZeroByThree, arr -> arr.length, false, String.class, Integer.class));
            assertTrue(zipBytes < refs + refs / 2,
                    "empty 5-arg zip allocated " + zipBytes + " bytes; the snapshot alone is " + refs + ", so a second reference array was allocated");
        }

        // Unshared Object.class inputElementType allocates distinct Object[] per cell in sequential and parallel modes.
        final Matrix<Object> o1 = Matrix.wrap(Object.class, new Object[][] { { "a", "b" }, { "c", "d" } });
        final Matrix<Object> o2 = Matrix.wrap(Object.class, new Object[][] { { 1, 2 }, { 3, 4 } });
        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            final Set<Object[]> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            final Matrix<String> out = under(mode, () -> Matrices.zip(List.of(o1, o2), arr -> {
                synchronized (seen) {
                    assertTrue(seen.add(arr));
                }
                return arr[0] + ":" + arr[1];
            }, false, Object.class, String.class));
            assertEquals(4, seen.size());
            assertArrayEquals(new String[] { "a:1", "b:2" }, out.rowCopy(0));
            assertArrayEquals(new String[] { "c:3", "d:4" }, out.rowCopy(1));
        }
    }

    @Test
    void checkThirdShapeForZipCitesParamCWhenNull() throws Exception {
        final Method checkThird = Matrices.class.getDeclaredMethod("checkThirdShapeForZip", AbstractMatrix.class, AbstractMatrix.class);
        checkThird.setAccessible(true);
        final IntMatrix a = IntMatrix.wrap(new int[][] { { 1 } });
        final InvocationTargetException wrapped = assertThrows(InvocationTargetException.class, () -> checkThird.invoke(null, a, null));
        assertTrue(wrapped.getCause() instanceof IllegalArgumentException);
        assertTrue(wrapped.getCause().getMessage().contains("'" + cs.c + "'"), wrapped.getCause().getMessage());
    }

    @Test
    void parallelModeFastPathAndThreadLocalCleanupWorkAcrossThreads() throws Exception {
        assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
        // Setting FORCE_OFF when already FORCE_OFF must be an idempotent no-op.
        Matrices.setParallelMode(ParallelMode.FORCE_OFF);
        assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());

        // Run in a dedicated thread that toggles AUTO -> FORCE_ON -> FORCE_OFF, verifying main thread stays FORCE_OFF.
        final AtomicBoolean workerOk = new AtomicBoolean();
        final Thread worker = new Thread(() -> {
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode()));
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
            workerOk.set(true);
        });
        worker.start();
        worker.join();
        assertTrue(workerOk.get());
        assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void resolveCommonElementTypeIsLinearOnLargeHomogeneousAndHeterogeneousCollections() {
        final int n = 50_000;
        final Matrix intMat = Matrix.empty(Integer.class);
        final Matrix dblMat = Matrix.empty(Double.class);
        final Matrix numMat = Matrix.empty(Number.class);

        final Matrix[] homogeneous = new Matrix[n];
        Arrays.fill(homogeneous, intMat);
        assertEquals(Integer.class, Matrices.resolveCommonElementType(homogeneous));

        final Matrix[] withSuperAtEnd = homogeneous.clone();
        withSuperAtEnd[n - 1] = numMat;
        assertEquals(Number.class, Matrices.resolveCommonElementType(withSuperAtEnd));

        final Matrix[] mixedNums = new Matrix[n];
        for (int i = 0; i < n; i++) {
            mixedNums[i] = (i & 1) == 0 ? intMat : dblMat;
        }
        assertEquals(Number.class, Matrices.resolveCommonElementType(mixedNums));

        // Multi-dimensional reference array inputs.
        final Matrix arrInt = Matrix.empty(Integer[][].class);
        final Matrix arrDbl = Matrix.empty(Double[][].class);
        final Matrix[] mixedArrs = new Matrix[n];
        for (int i = 0; i < n; i++) {
            mixedArrs[i] = (i & 1) == 0 ? arrInt : arrDbl;
        }
        assertEquals(Number[][].class, Matrices.resolveCommonElementType(mixedArrs));
    }

    @Test
    void mapIndicesAndMapIndicesToIntOptimizeToArrayToListAndDoNotRetainMapperWhenEmpty() throws Exception {
        final Object marker = new Object();
        final com.landawn.abacus.util.Throwables.IntBiFunction<String, RuntimeException> objMapper = (r, c) -> marker.toString() + r + ":" + c;
        final com.landawn.abacus.util.Throwables.IntBinaryOperator<RuntimeException> intMapper = (r, c) -> marker.hashCode() + r * 10 + c;

        // Empty region must not retain mapper or marker, and must preserve parallel flag when supported.
        final Stream<String> emptySeq = Matrices.mapIndices(2, 2, 0, 5, objMapper, false);
        assertFalse(retains(emptySeq, objMapper));
        assertFalse(retains(emptySeq, marker));
        assertEquals(List.of(), emptySeq.toList());

        final IntStream emptyIntSeq = Matrices.mapIndicesToInt(0, 5, 3, 3, intMapper, false);
        assertFalse(retains(emptyIntSeq, intMapper));
        assertFalse(retains(emptyIntSeq, marker));
        assertArrayEquals(new int[0], emptyIntSeq.toArray());

        // Partial advance + toList / toArray + exact cursor preservation on mapper exception.
        final ObjIteratorEx<String> objIt = (ObjIteratorEx<String>) Matrices.mapIndices(1, 3, 2, 5, (r, c) -> r + "," + c, false).iterator();
        assertEquals("1,2", objIt.next());
        objIt.advance(1); // skip 1,3
        assertEquals(List.of("1,4", "2,2", "2,3", "2,4"), objIt.toList());
        assertFalse(objIt.hasNext());

        final ObjIteratorEx<String> failingObjIt = (ObjIteratorEx<String>) Matrices.mapIndices(0, 2, 0, 2, (r, c) -> {
            if (r == 1 && c == 0) {
                throw new IllegalStateException("stop");
            }
            return r + "," + c;
        }, false).iterator();
        assertThrows(IllegalStateException.class, failingObjIt::toList);
        // Cursor advanced past the failing element (matching next() behavior) so (1,1) remains.
        assertEquals("1,1", failingObjIt.next());
        assertFalse(failingObjIt.hasNext());

        final IntIteratorEx intIt = (IntIteratorEx) Matrices.mapIndicesToInt(1, 3, 2, 5, (r, c) -> r * 10 + c, false).iterator();
        assertEquals(12, intIt.nextInt());
        assertArrayEquals(new int[] { 13, 14, 22, 23, 24 }, intIt.toArray());
        assertFalse(intIt.hasNext());

        final IntIteratorEx failingIntIt = (IntIteratorEx) Matrices.mapIndicesToInt(0, 2, 0, 2, (r, c) -> {
            if (r == 1 && c == 0) {
                throw new IllegalStateException("stop");
            }
            return r * 10 + c;
        }, false).iterator();
        assertThrows(IllegalStateException.class, failingIntIt::toArray);
        assertEquals(11, failingIntIt.nextInt());
        assertFalse(failingIntIt.hasNext());
    }

    // ---- 3. Matrix<T> fixes & optimizations ----

    @Test
    void matrixStackNullTargetElementTypeReportsTargetElementType() {
        final Matrix<String> a = Matrix.wrap(String.class, new String[][] { { "a" } });
        final Matrix<String> b = Matrix.wrap(String.class, new String[][] { { "b" } });

        final IllegalArgumentException vEx = assertThrows(IllegalArgumentException.class, () -> a.stackVertically(b, null));
        assertTrue(vEx.getMessage().contains("'" + cs.targetElementType + "'"), vEx.getMessage());

        final IllegalArgumentException hEx = assertThrows(IllegalArgumentException.class, () -> a.stackHorizontally(b, null));
        assertTrue(hEx.getMessage().contains("'" + cs.targetElementType + "'"), hEx.getMessage());
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked", "deprecation" })
    void matrixResizePadAndOfDiagonalsFailFastBeforeHugeAllocations() {
        final Matrix<Integer> base = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        // Adding 0 cells with an incompatible defaultValue must succeed (documented contract).
        final Matrix<Integer> shrunk = ((Matrix) base).resize(2, 0, "not-an-int");
        assertEquals(2, shrunk.rowCount());
        assertEquals(0, shrunk.columnCount());
        final Matrix<Integer> paddedEmpty = ((Matrix) Matrix.empty(Integer.class)).pad(0, 5, 0, 0, "not-an-int");
        assertEquals(5, paddedEmpty.rowCount());
        assertEquals(0, paddedEmpty.columnCount());

        // Adding cells with an incompatible defaultValue must throw ArrayStoreException immediately without huge allocation.
        if (threads != null) {
            assertThrows(ArrayStoreException.class, () -> ((Matrix) base).resize(3, 2, "bad"));
            final long resizeAlloc = allocatedBytes(threads, () -> assertThrows(ArrayStoreException.class, () -> ((Matrix) base).resize(50_000, 100, "bad")));
            final long padAlloc = allocatedBytes(threads, () -> assertThrows(ArrayStoreException.class, () -> ((Matrix) base).pad(0, 50_000, 0, 100, "bad")));
            assertTrue(resizeAlloc < 65_536, "Matrix.resize allocated too much before ArrayStoreException: " + resizeAlloc);
            assertTrue(padAlloc < 65_536, "Matrix.pad allocated too much before ArrayStoreException: " + padAlloc);
        } else {
            assertThrows(ArrayStoreException.class, () -> ((Matrix) base).resize(100, 100, "bad"));
            assertThrows(ArrayStoreException.class, () -> ((Matrix) base).pad(0, 100, 0, 100, "bad"));
        }

        // ofDiagonals(Class, T[], T[]): center cell of antiDiagonal overwritten by mainDiagonal must NOT falsely reject.
        final Object[] mainOk = new Object[] { "a", "center", "c" };
        final Object[] antiBadCenterOnly = new Object[] { "x", 999, "z" };
        final Matrix<String> diag = ((Matrix<String>) (Matrix) Matrix.ofDiagonals((Class) String.class, mainOk, antiBadCenterOnly));
        assertEquals("center", diag.get(1, 1));
        assertEquals("x", diag.get(0, 2));
        assertEquals("z", diag.get(2, 0));

        // Non-overwritten incompatible element in antiDiagonal must throw ArrayStoreException before O(n^2) allocation.
        final Object[] largeMain = new Object[2000];
        final Object[] largeAnti = new Object[2000];
        largeAnti[0] = 12345;
        if (threads != null) {
            assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) String.class, new Object[] { "a", "b" }, new Object[] { 1, "y" }));
            final long diagAlloc = allocatedBytes(threads,
                    () -> assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) String.class, largeMain, largeAnti)));
            assertTrue(diagAlloc < 65_536, "Matrix.ofDiagonals allocated too much before ArrayStoreException: " + diagAlloc);
        } else {
            assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) String.class, largeMain, largeAnti));
        }

        // Deprecated ofDiagonals(T[], T[]) returns fresh 0x0 outer array.
        final Matrix<String> e1 = Matrix.ofDiagonals(new String[0], new String[0]);
        final Matrix<String> e2 = Matrix.ofDiagonals(new String[0], new String[0]);
        assertNotSame(e1.unsafeBackingArray(), e2.unsafeBackingArray());
        assertEquals(String.class, e1.elementType());
    }

    @Test
    void matrixStreamZeroAllocAliasingWideDatasetAndEqualsFastPaths() {
        // Zero-allocation single-element aliasing in antiDiagonalStream.toArray(rowView) & columnStream.toArray(rowView).
        for (final int n : new int[] { 1, 2, 3, 4, 5 }) {
            for (int targetRow = 0; targetRow < n; targetRow++) {
                for (int skip = 0; skip <= n; skip++) {
                    final Integer[][] raw = new Integer[n][n];
                    for (int i = 0; i < n; i++) {
                        for (int j = 0; j < n; j++) {
                            raw[i][j] = i * 100 + j;
                        }
                    }

                    final Matrix<Integer> mAnti = Matrix.copyOf(Integer.class, raw);
                    final Integer[] expectedAnti = mAnti.antiDiagonalStream().skip(skip).toArray(Integer[]::new);
                    final ObjIteratorEx<Integer> antiIt = (ObjIteratorEx<Integer>) mAnti.antiDiagonalStream().iterator();
                    antiIt.advance(skip);
                    final Integer[] aliasedAnti = mAnti.rowView(targetRow);
                    assertSame(aliasedAnti, antiIt.toArray(aliasedAnti));
                    assertArrayEquals(expectedAnti, Arrays.copyOf(aliasedAnti, expectedAnti.length));

                    for (int col = 0; col < n; col++) {
                        final Matrix<Integer> mCol = Matrix.copyOf(Integer.class, raw);
                        final Integer[] expectedCol = mCol.columnStreams().skip(col).findFirst().orElseThrow().skip(skip).toArray(Integer[]::new);
                        final ObjIteratorEx<Integer> colIt = (ObjIteratorEx<Integer>) mCol.columnStreams().skip(col).findFirst().orElseThrow().iterator();
                        colIt.advance(skip);
                        final Integer[] aliasedCol = mCol.rowView(targetRow);
                        assertSame(aliasedCol, colIt.toArray(aliasedCol));
                        assertArrayEquals(expectedCol, Arrays.copyOf(aliasedCol, expectedCol.length));
                    }
                }
            }
        }

        // Wide toDataset (columnCount > 32) and degenerate 0xN / Nx0 datasets & equals.
        final int cols = 80;
        final int rows = 10;
        final Integer[][] data = new Integer[rows][cols];
        final List<String> colNames = new ArrayList<>(cols);
        for (int j = 0; j < cols; j++) {
            colNames.add("c" + j);
            for (int i = 0; i < rows; i++) {
                data[i][j] = i * 1000 + j;
            }
        }
        final Matrix<Integer> wide = Matrix.wrap(Integer.class, data);
        final Dataset ds = wide.toDataset(colNames);
        assertEquals(rows, ds.size());
        for (int j = 0; j < cols; j++) {
            final List<Object> column = ds.getColumn("c" + j);
            assertEquals(rows, column.size());
            for (int i = 0; i < rows; i++) {
                assertEquals(i * 1000 + j, column.get(i));
            }
        }

        final Dataset zeroRowDs = Matrix.empty(String.class, 4).toDataset(List.of("a", "b", "c", "d"));
        assertEquals(0, zeroRowDs.size());
        assertEquals(4, zeroRowDs.columnCount());

        final Dataset zeroColTransposed = Matrix.wrap(String.class, new String[3][0]).toTransposedDataset(List.of("r0", "r1", "r2"));
        assertEquals(0, zeroColTransposed.size());
        assertEquals(3, zeroColTransposed.columnCount());

        assertEquals(Matrix.wrap(String.class, new String[5][0]), Matrix.wrap(String.class, new String[5][0]));
        assertFalse(Matrix.wrap(String.class, new String[5][0]).equals(Matrix.wrap(String.class, new String[4][0])));
    }

    // ---- 4. All 8 primitive matrices: O(1) aliasing, skinny rotations/transposes, tiled columnMajorStream.toArray, stream non-retention ----

    @Test
    void primitiveSetColumnAndSetAntiDiagonalO1AliasingMatchesDeepCopyAcrossAllEightTypes() {
        final Random rng = new Random(42);

        for (final int[] shape : new int[][] { { 1, 1 }, { 2, 2 }, { 3, 3 }, { 4, 4 }, { 5, 5 }, { 7, 4 }, { 4, 7 } }) {
            final int r = shape[0];
            final int c = shape[1];

            // BooleanMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final BooleanMatrix m = BooleanMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final BooleanMatrix ref = m.copy();
                        final BooleanMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final BooleanMatrix ref = m.copy();
                    final BooleanMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }

            // ByteMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final ByteMatrix m = ByteMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final ByteMatrix ref = m.copy();
                        final ByteMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final ByteMatrix ref = m.copy();
                    final ByteMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }

            // CharMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final CharMatrix m = CharMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final CharMatrix ref = m.copy();
                        final CharMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final CharMatrix ref = m.copy();
                    final CharMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }

            // ShortMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final ShortMatrix m = ShortMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final ShortMatrix ref = m.copy();
                        final ShortMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final ShortMatrix ref = m.copy();
                    final ShortMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }

            // IntMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final IntMatrix m = IntMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final IntMatrix ref = m.copy();
                        final IntMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final IntMatrix ref = m.copy();
                    final IntMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }

            // LongMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final LongMatrix m = LongMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final LongMatrix ref = m.copy();
                        final LongMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final LongMatrix ref = m.copy();
                    final LongMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }

            // FloatMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final FloatMatrix m = FloatMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final FloatMatrix ref = m.copy();
                        final FloatMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final FloatMatrix ref = m.copy();
                    final FloatMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }

            // DoubleMatrix
            for (int srcRow = 0; srcRow < r; srcRow++) {
                final DoubleMatrix m = DoubleMatrix.random(r, c, rng);
                if (r == c) {
                    for (int col = 0; col < c; col++) {
                        final DoubleMatrix ref = m.copy();
                        final DoubleMatrix act = m.copy();
                        ref.setColumn(col, ref.rowCopy(srcRow));
                        act.setColumn(col, act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
                if (c == Math.min(r, c)) {
                    final DoubleMatrix ref = m.copy();
                    final DoubleMatrix act = m.copy();
                    ref.setAntiDiagonal(ref.rowCopy(srcRow));
                    act.setAntiDiagonal(act.rowView(srcRow));
                    assertEquals(ref, act);
                }
            }
        }
    }

    @Test
    void skinnyAndTiledRotationsTransposeAndColumnMajorToArrayMatchReferenceAcrossAllNineTypes() {
        final Random rng = new Random(99);

        for (final int[] shape : new int[][] { { 1, 100 }, { 100, 1 }, { 2, 100 }, { 100, 2 }, { 17, 90 }, { 90, 17 }, { 70, 70 } }) {
            final int rows = shape[0];
            final int cols = shape[1];

            final IntMatrix im = IntMatrix.random(rows, cols, rng);
            verifyShapeOpsAndColumnMajor(im, rows, cols);

            final BooleanMatrix bm = BooleanMatrix.random(rows, cols, rng);
            assertEquals(bm, bm.transpose().transpose());
            assertEquals(bm, bm.rotate90().rotate270());
            assertEquals(bm.rotate180(), bm.rotate90().rotate90());
            final Boolean[] bmExpected = new Boolean[rows * cols];
            for (int j = 0, k = 0; j < cols; j++) {
                for (int i = 0; i < rows; i++) {
                    bmExpected[k++] = bm.get(i, j);
                }
            }
            assertArrayEquals(bmExpected, bm.columnMajorStream().toArray(Boolean[]::new));
            final ObjIteratorEx<Boolean> bmIt = (ObjIteratorEx<Boolean>) bm.columnMajorStream().iterator();
            bmIt.advance(Math.min(rows + 1, rows * cols));
            assertArrayEquals(Arrays.copyOfRange(bmExpected, Math.min(rows + 1, rows * cols), bmExpected.length), bmIt.toArray(new Boolean[0]));

            final ByteMatrix by = ByteMatrix.random(rows, cols, rng);
            assertEquals(by, by.transpose().transpose());
            assertEquals(by, by.rotate90().rotate270());
            assertEquals(by.transpose().flatten(), by.columnMajorStream().toByteList());

            final CharMatrix cm = CharMatrix.random(rows, cols, rng);
            assertEquals(cm, cm.transpose().transpose());
            assertEquals(cm, cm.rotate90().rotate270());
            assertEquals(cm.transpose().flatten(), cm.columnMajorStream().toCharList());

            final ShortMatrix sm = ShortMatrix.random(rows, cols, rng);
            assertEquals(sm, sm.transpose().transpose());
            assertEquals(sm, sm.rotate90().rotate270());
            assertEquals(sm.transpose().flatten(), sm.columnMajorStream().toShortList());

            final LongMatrix lm = LongMatrix.random(rows, cols, rng);
            assertEquals(lm, lm.transpose().transpose());
            assertEquals(lm, lm.rotate90().rotate270());
            assertEquals(lm.transpose().flatten(), lm.columnMajorStream().toLongList());

            final FloatMatrix fm = FloatMatrix.random(rows, cols, rng);
            assertEquals(fm, fm.transpose().transpose());
            assertEquals(fm, fm.rotate90().rotate270());
            assertEquals(fm.transpose().flatten(), fm.columnMajorStream().toFloatList());

            final DoubleMatrix dm = DoubleMatrix.random(rows, cols, rng);
            assertEquals(dm, dm.transpose().transpose());
            assertEquals(dm, dm.rotate90().rotate270());
            assertEquals(dm.transpose().flatten(), dm.columnMajorStream().toDoubleList());

            final Matrix<Integer> gm = im.boxed();
            assertEquals(gm, gm.transpose().transpose());
            assertEquals(gm, gm.rotate90().rotate270());
            assertEquals(gm.rotate180(), gm.rotate90().rotate90());
        }
    }

    private static void verifyShapeOpsAndColumnMajor(final IntMatrix m, final int rows, final int cols) {
        final IntMatrix t = m.transpose();
        final IntMatrix r90 = m.rotate90();
        final IntMatrix r270 = m.rotate270();
        assertEquals(cols, t.rowCount());
        assertEquals(rows, t.columnCount());

        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                final int v = m.get(i, j);
                assertEquals(v, t.get(j, i));
                assertEquals(v, r90.get(j, rows - 1 - i));
                assertEquals(v, r270.get(cols - 1 - j, i));
            }
        }

        // Partial column advance before tiled toArray().
        final int[] expected = t.flatten().toArray();
        final int skip = Math.min(rows > 1 ? rows / 2 : 1, expected.length);
        final IntIteratorEx it = (IntIteratorEx) m.columnMajorStream().iterator();
        it.advance(skip);
        assertArrayEquals(Arrays.copyOfRange(expected, skip, expected.length), it.toArray());
    }

    @Test
    void exhaustedPrimitiveStreamIteratorsReleaseBackingStorageAndEmptyRowColStreamsDoNotRetainMatrix() throws Exception {
        final BooleanMatrix bm = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } });
        final ByteMatrix by = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
        final CharMatrix cm = CharMatrix.wrap(new char[][] { { 'a', 'b' }, { 'c', 'd' } });
        final ShortMatrix sm = ShortMatrix.wrap(new short[][] { { 1, 2 }, { 3, 4 } });
        final IntMatrix im = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
        final LongMatrix lm = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
        final FloatMatrix fm = FloatMatrix.wrap(new float[][] { { 1, 2 }, { 3, 4 } });
        final DoubleMatrix dm = DoubleMatrix.wrap(new double[][] { { 1, 2 }, { 3, 4 } });

        // Exhaust via toArray / toList / next and verify that neither the matrix, nor its backing array (the real one, m.a:
        // unsafeBackingArray() returns a fresh clone that no iterator could hold), nor a backing row is retained. Each
        // iterator used to read its factory parameter in a field initializer, so javac kept the array in a hidden
        // val$backingRows field even after the iterator cleared its own reference.
        final ObjIteratorEx<Boolean> bmIt = (ObjIteratorEx<Boolean>) bm.rowMajorStream().iterator();
        bmIt.toList();
        assertFalse(retains(bmIt, bm));
        assertFalse(retains(bmIt, bm.a));
        assertFalse(retains(bmIt, bm.rowView(0)));

        final ByteIteratorEx byIt = (ByteIteratorEx) by.columnMajorStream().iterator();
        byIt.toArray();
        assertFalse(retains(byIt, by));
        assertFalse(retains(byIt, by.a));
        assertFalse(retains(byIt, by.rowView(0)));

        final CharIteratorEx cmIt = (CharIteratorEx) cm.mainDiagonalStream().iterator();
        cmIt.count();
        assertFalse(retains(cmIt, cm));
        assertFalse(retains(cmIt, cm.a));
        assertFalse(retains(cmIt, cm.rowView(0)));

        final ShortIteratorEx smIt = (ShortIteratorEx) sm.antiDiagonalStream().iterator();
        smIt.advance(10);
        assertFalse(retains(smIt, sm));
        assertFalse(retains(smIt, sm.a));
        assertFalse(retains(smIt, sm.rowView(0)));

        final IntIteratorEx imIt = (IntIteratorEx) im.rowMajorStream().iterator();
        while (imIt.hasNext()) {
            imIt.nextInt();
        }
        assertFalse(retains(imIt, im));
        assertFalse(retains(imIt, im.a));
        assertFalse(retains(imIt, im.rowView(0)));

        final LongIteratorEx lmIt = (LongIteratorEx) lm.columnMajorStream().iterator();
        lmIt.toArray();
        assertFalse(retains(lmIt, lm));
        assertFalse(retains(lmIt, lm.a));
        assertFalse(retains(lmIt, lm.rowView(0)));

        final FloatIteratorEx fmIt = (FloatIteratorEx) fm.rowMajorStream().iterator();
        fmIt.toArray();
        assertFalse(retains(fmIt, fm));
        assertFalse(retains(fmIt, fm.a));
        assertFalse(retains(fmIt, fm.rowView(0)));

        final DoubleIteratorEx dmIt = (DoubleIteratorEx) dm.columnMajorStream().iterator();
        dmIt.toArray();
        assertFalse(retains(dmIt, dm));
        assertFalse(retains(dmIt, dm.a));
        assertFalse(retains(dmIt, dm.rowView(0)));

        // Degenerate N x 0 rowStreams and 0 x N columnStreams must not retain the matrix even BEFORE consumption.
        final IntMatrix nx0 = IntMatrix.wrap(new int[10][0]);
        final IntMatrix zeroXn = IntMatrix.empty().resize(0, 10);
        final Stream<IntStream> nx0Rows = nx0.rowStreams();
        final Stream<IntStream> zeroXnCols = zeroXn.columnStreams();
        assertFalse(retains(nx0Rows, nx0));
        assertFalse(retains(nx0Rows, nx0.a));
        assertFalse(retains(zeroXnCols, zeroXn));
        assertFalse(retains(zeroXnCols, zeroXn.a));
        assertEquals(10L, nx0Rows.count());
        assertEquals(10L, zeroXnCols.count());
    }

    /**
     * Every stream iterator of the eight primitive classes must hold its backing rows only in the field it clears on
     * exhaustion. An anonymous iterator that reads a factory parameter anywhere in its body (even in a field initializer)
     * makes javac keep a hidden {@code final val$...} copy of it, which no later {@code rows = null} can release.
     */
    @Test
    void primitiveStreamIteratorClassesCaptureNoBackingArrayInASyntheticField() throws Exception {
        int iteratorClasses = 0;

        for (final Class<?> matrixClass : new Class<?>[] { BooleanMatrix.class, ByteMatrix.class, CharMatrix.class, ShortMatrix.class, IntMatrix.class,
                LongMatrix.class, FloatMatrix.class, DoubleMatrix.class }) {
            for (int n = 1; n < 200; n++) {
                final Class<?> inner;

                try {
                    inner = Class.forName(matrixClass.getName() + "$" + n);
                } catch (final ClassNotFoundException e) {
                    continue;
                }

                if (!java.util.Iterator.class.isAssignableFrom(inner) && !inner.getSuperclass().getSimpleName().endsWith("IteratorEx")
                        && !inner.getSuperclass().getSimpleName().startsWith("RowsBacked")) {
                    continue;
                }

                iteratorClasses++;

                for (final Field field : inner.getDeclaredFields()) {
                    assertFalse(field.isSynthetic() && field.getType().isArray() && field.getType().getComponentType().isArray(),
                            inner.getName() + " captures the backing rows in synthetic field " + field.getName());
                }
            }
        }

        assertTrue(iteratorClasses >= 8 * 7, "found only " + iteratorClasses + " iterator classes");
    }

    @Test
    void booleanMatrixResizeUnseededRandomAndParallelCountTrueWorkCorrectly() {
        // Resize growing rows with 0 columns must produce identity-distinct empty rows.
        final BooleanMatrix resized = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }).resize(4, 0, true);
        assertEquals(4, resized.rowCount());
        assertEquals(0, resized.columnCount());
        for (int i = 0; i < 4; i++) {
            for (int j = i + 1; j < 4; j++) {
                assertNotSame(resized.rowView(i), resized.rowView(j));
            }
        }
        assertEquals(resized, BooleanMatrix.wrap(resized.unsafeBackingArray()));

        // Unseeded random(int, int) and randomRow(int) with 64-bit unpacking.
        final BooleanMatrix rnd = BooleanMatrix.random(10, 70);
        assertEquals(10, rnd.rowCount());
        assertEquals(70, rnd.columnCount());
        final long trues = rnd.countTrue();
        assertTrue(trues > 0 && trues < 700, "Expected mix of true and false, got trueCount=" + trues);
        assertEquals(trues, under(ParallelMode.FORCE_ON, rnd::countTrue));
        assertEquals(65, BooleanMatrix.randomRow(65).columnCount());

        // BooleanMatrix element streams toArray reject incompatible component type before resizing & preserve cursor.
        final ObjIteratorEx<Boolean> it = (ObjIteratorEx<Boolean>) rnd.rowMajorStream().iterator();
        assertThrows(NullPointerException.class, () -> it.toArray((Boolean[]) null));
        assertThrows(ArrayStoreException.class, () -> it.toArray(new String[0]));
        assertEquals(700L, it.count());
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void directUnboxHandlesErasedObjectArraysNullsAndParallelConversionsAcrossAllEightTypes() {
        final Matrix<Boolean> erasedBool = (Matrix) Matrix.wrap(Object.class, new Object[][] { { Boolean.TRUE, null }, { Boolean.FALSE, Boolean.TRUE } });
        final Matrix<Byte> erasedByte = (Matrix) Matrix.wrap(Object.class, new Object[][] { { (byte) 1, null }, { (byte) -2, (byte) 3 } });
        final Matrix<Character> erasedChar = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 'a', null }, { 'z', '\n' } });
        final Matrix<Short> erasedShort = (Matrix) Matrix.wrap(Object.class, new Object[][] { { (short) 1, null }, { (short) -2, (short) 3 } });
        final Matrix<Integer> erasedInt = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1, null }, { -2, 3 } });
        final Matrix<Long> erasedLong = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1L, null }, { -2L, 3L } });
        final Matrix<Float> erasedFloat = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1.5f, null }, { -0.0f, Float.NaN } });
        final Matrix<Double> erasedDouble = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1.5d, null }, { -0.0d, Double.NaN } });

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }), under(mode, () -> BooleanMatrix.unbox(erasedBool)));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 1, 0 }, { -2, 3 } }), under(mode, () -> ByteMatrix.unbox(erasedByte)));
            assertEquals(CharMatrix.wrap(new char[][] { { 'a', '\0' }, { 'z', '\n' } }), under(mode, () -> CharMatrix.unbox(erasedChar)));
            assertEquals(ShortMatrix.wrap(new short[][] { { 1, 0 }, { -2, 3 } }), under(mode, () -> ShortMatrix.unbox(erasedShort)));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 0 }, { -2, 3 } }), under(mode, () -> IntMatrix.unbox(erasedInt)));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 0L }, { -2L, 3L } }), under(mode, () -> LongMatrix.unbox(erasedLong)));
            assertEquals(FloatMatrix.wrap(new float[][] { { 1.5f, 0f }, { -0.0f, Float.NaN } }), under(mode, () -> FloatMatrix.unbox(erasedFloat)));
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.5d, 0d }, { -0.0d, Double.NaN } }), under(mode, () -> DoubleMatrix.unbox(erasedDouble)));

            assertSame(BooleanMatrix.empty(), under(mode, () -> BooleanMatrix.unbox(Matrix.empty(Boolean.class))));
            assertSame(ByteMatrix.empty(), under(mode, () -> ByteMatrix.unbox(Matrix.empty(Byte.class))));
            assertSame(CharMatrix.empty(), under(mode, () -> CharMatrix.unbox(Matrix.empty(Character.class))));
            assertSame(ShortMatrix.empty(), under(mode, () -> ShortMatrix.unbox(Matrix.empty(Short.class))));
            assertSame(IntMatrix.empty(), under(mode, () -> IntMatrix.unbox(Matrix.empty(Integer.class))));
            assertSame(LongMatrix.empty(), under(mode, () -> LongMatrix.unbox(Matrix.empty(Long.class))));
            assertSame(FloatMatrix.empty(), under(mode, () -> FloatMatrix.unbox(Matrix.empty(Float.class))));
            assertSame(DoubleMatrix.empty(), under(mode, () -> DoubleMatrix.unbox(Matrix.empty(Double.class))));
        }

        // Parallel boxed() and numeric conversions match sequential exactly.
        final IntMatrix im = IntMatrix.random(20, 40, new Random(11));
        assertEquals(under(ParallelMode.FORCE_OFF, im::boxed), under(ParallelMode.FORCE_ON, im::boxed));
        assertEquals(under(ParallelMode.FORCE_OFF, im::toLongMatrix), under(ParallelMode.FORCE_ON, im::toLongMatrix));
        assertEquals(under(ParallelMode.FORCE_OFF, im::toFloatMatrix), under(ParallelMode.FORCE_ON, im::toFloatMatrix));
        assertEquals(under(ParallelMode.FORCE_OFF, im::toDoubleMatrix), under(ParallelMode.FORCE_ON, im::toDoubleMatrix));
    }

    @Test
    void boundedMemoryStripMinedAndExactMatrixMultiplicationsWorkCorrectly() {
        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        // 1. ByteMatrix: widened product on a result wider than the old 2048-column strips & exact columnCount==1 / wide results.
        final ByteMatrix bLeft = ByteMatrix.random(6, 12, new Random(1));
        final ByteMatrix bRight = ByteMatrix.random(12, 2500, new Random(2));
        final LongMatrix bWidenedSeq = under(ParallelMode.FORCE_OFF, () -> bLeft.matrixMultiplyWidened(bRight));
        final LongMatrix bWidenedPar = under(ParallelMode.FORCE_ON, () -> bLeft.matrixMultiplyWidened(bRight));
        assertEquals(bWidenedSeq, bWidenedPar);
        for (int i = 0; i < 6; i++) {
            for (final int j : new int[] { 0, 1, 2047, 2048, 2499 }) {
                long sum = 0;
                for (int k = 0; k < 12; k++) {
                    sum += (long) bLeft.get(i, k) * bRight.get(k, j);
                }
                assertEquals(sum, bWidenedSeq.get(i, j));
            }
        }

        // ByteMatrix.matrixMultiplyExact: columnCount==1 fast path & bounded memory on 1 x 50_000 result.
        assertEquals(ByteMatrix.wrap(new byte[][] { { 12 } }), ByteMatrix.wrap(new byte[][] { { 3 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { 4 } })));
        assertThrows(ArithmeticException.class,
                () -> ByteMatrix.wrap(new byte[][] { { -128 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { -1 } })));
        final ByteMatrix bWideL = ByteMatrix.wrap(new byte[][] { { 1, 1 } });
        final ByteMatrix bWideR = ByteMatrix.empty().resize(2, 50_000, (byte) 1);
        final ByteMatrix bWideProd = bWideL.matrixMultiplyExact(bWideR);
        assertEquals((byte) 2, bWideProd.get(0, 49_999));

        // ByteMatrix worst case around MAX_EXACT_INT_DOT_LENGTH (131,071 terms of (-128) * (-128) = 16,384 still fit in an int;
        // one more term needs the long accumulator). Widened results are exact on both sides of the boundary; Exact rejects
        // them, and accepts a cancelling dot product of the same length.
        for (final int k : new int[] { 131_071, 131_072 }) {
            final byte[][] minLeft = new byte[1][k];
            final byte[][] minRight = new byte[k][1];
            final byte[][] alternating = new byte[k][1];
            Arrays.fill(minLeft[0], Byte.MIN_VALUE);

            for (int t = 0; t < k; t++) {
                minRight[t][0] = Byte.MIN_VALUE;
                alternating[t][0] = (byte) (t % 2 == 0 ? 1 : -1);
            }

            final ByteMatrix l = ByteMatrix.wrap(minLeft);
            assertEquals(16_384L * k, l.matrixMultiplyWidened(ByteMatrix.wrap(minRight)).get(0, 0), "widened k=" + k);
            assertThrows(ArithmeticException.class, () -> l.matrixMultiplyExact(ByteMatrix.wrap(minRight)), "exact k=" + k);
            // -128 * (+1 - 1 + 1 ...): 0 for an even k, -128 for an odd one, both in range.
            assertEquals(k % 2 == 0 ? 0 : -128, l.matrixMultiplyExact(ByteMatrix.wrap(alternating)).get(0, 0), "cancelling exact k=" + k);
        }

        // 2. ShortMatrix: 32-bit int product with Short.MIN_VALUE * Short.MIN_VALUE = 2^30, columnCount==1.
        final ShortMatrix sMin = ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE, Short.MIN_VALUE } });
        final ShortMatrix sMinR = ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE }, { Short.MIN_VALUE } });
        assertEquals(LongMatrix.wrap(new long[][] { { 2L * (1L << 30) } }), sMin.matrixMultiplyWidened(sMinR));
        assertEquals(ShortMatrix.wrap(new short[][] { { -32768 } }),
                ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE } }).matrixMultiplyExact(ShortMatrix.wrap(new short[][] { { 1 } })));
        assertThrows(ArithmeticException.class,
                () -> ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE } }).matrixMultiplyExact(ShortMatrix.wrap(new short[][] { { -1 } })));

        // ShortMatrix plain multiply strip-mines result columns past MATRIX_MULTIPLY_SHORT_TILE_J (8192) when k >= 2; widened and
        // exact products of the same wide shape run the full-width kernels. All three must match a naive reference.
        final ShortMatrix sWideL = ShortMatrix.random(2, 3, new Random(3));
        final ShortMatrix sWideR = ShortMatrix.random(3, 9000, new Random(4));
        final ShortMatrix sSmallR = ShortMatrix.wrap(new short[3][9000]);

        for (int t = 0; t < 3; t++) {
            for (int j = 0; j < 9000; j++) {
                sSmallR.set(t, j, (short) (j % 7 - 3));
            }
        }

        final ShortMatrix sWideProd = under(ParallelMode.FORCE_OFF, () -> sWideL.matrixMultiply(sWideR));
        final LongMatrix sWidened = under(ParallelMode.FORCE_OFF, () -> sWideL.matrixMultiplyWidened(sWideR));
        final ShortMatrix sSmallL = ShortMatrix.wrap(new short[][] { { 1, -2, 3 }, { -4, 5, -6 } });
        final ShortMatrix sExact = sSmallL.matrixMultiplyExact(sSmallR);

        for (int i = 0; i < 2; i++) {
            for (int j = 0; j < 9000; j++) {
                long dot = 0;
                long smallDot = 0;

                for (int t = 0; t < 3; t++) {
                    dot += (long) sWideL.get(i, t) * sWideR.get(t, j);
                    smallDot += (long) sSmallL.get(i, t) * sSmallR.get(t, j);
                }

                assertEquals((short) dot, sWideProd.get(i, j), "short multiply (" + i + "," + j + ")");
                assertEquals(dot, sWidened.get(i, j), "short widened (" + i + "," + j + ")");
                assertEquals((short) smallDot, sExact.get(i, j), "short exact (" + i + "," + j + ")");
            }
        }

        // 3. IntMatrix: 96-bit exact accumulation over full-width rows, columnCount==1, long-overflow precedence.
        assertEquals(LongMatrix.wrap(new long[][] { { (long) Integer.MIN_VALUE * Integer.MIN_VALUE } }),
                IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } }).matrixMultiplyWidenedExact(IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } })));
        assertThrows(ArithmeticException.class,
                () -> IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } }).matrixMultiplyExact(IntMatrix.wrap(new int[][] { { -1 } })));

        // An int narrowing overflow in an early column still reports "long overflow" when a later column overflows 64 bits,
        // in the same row and in a later row.
        final int[] leftRow = new int[5];
        Arrays.fill(leftRow, Integer.MAX_VALUE);
        final int[][] rightLongOverflow = new int[5][600];
        rightLongOverflow[0][0] = 2; // col 0: integer overflow only
        for (int k = 0; k < 5; k++) {
            rightLongOverflow[k][550] = Integer.MAX_VALUE; // col 550: 5 * (2^31-1)^2 > Long.MAX_VALUE -> long overflow
        }
        final ArithmeticException longPrec = assertThrows(ArithmeticException.class,
                () -> IntMatrix.wrap(new int[][] { leftRow }).matrixMultiplyExact(IntMatrix.wrap(rightLongOverflow)));
        assertEquals("long overflow", longPrec.getMessage());
        final int[] smallRow = new int[5];
        smallRow[0] = Integer.MAX_VALUE; // row 0: only col 0 overflows int (2 * MAX); row 1 overflows long at col 550
        final ArithmeticException laterRowLongPrec = assertThrows(ArithmeticException.class,
                () -> IntMatrix.wrap(new int[][] { smallRow, leftRow }).matrixMultiplyExact(IntMatrix.wrap(rightLongOverflow)));
        assertEquals("long overflow", laterRowLongPrec.getMessage());
        final ArithmeticException intOnly = assertThrows(ArithmeticException.class,
                () -> IntMatrix.wrap(new int[][] { smallRow, new int[5] }).matrixMultiplyExact(IntMatrix.wrap(rightLongOverflow)));
        assertEquals("integer overflow", intOnly.getMessage());

        // Non-overflowing exact products equal the widened product value by value, on several rows and across the widths
        // where the column tiles used to split (512 columns): full-width rows must not drop or shift a column.
        for (final int width : new int[] { 1, 2, 511, 512, 513, 1025 }) {
            final IntMatrix eL = IntMatrix.random(5, 7, new Random(width));
            final IntMatrix eR = IntMatrix.random(7, width, new Random(width + 1)).map(v -> v >> 20);
            final IntMatrix eLs = eL.map(v -> v >> 20);
            final LongMatrix widened = eLs.matrixMultiplyWidened(eR);
            final IntMatrix exact = eLs.matrixMultiplyExact(eR);
            final LongMatrix widenedExact = eL.matrixMultiplyWidenedExact(eR);
            assertEquals(widened, exact.toLongMatrix(), "exact width " + width);
            assertEquals(eL.matrixMultiplyWidened(eR), widenedExact, "widened exact width " + width);
        }

        // 4. LongMatrix: matrix-vector N==1 fast path (including 0 * Long.MIN_VALUE == 0) & lazy row allocation on row-0 overflow.
        final LongMatrix mvL = LongMatrix.wrap(new long[][] { { 0L, 5L }, { 2L, 3L }, { -1L, 4L } });
        final LongMatrix mvR = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE }, { 10L } });
        assertEquals(LongMatrix.wrap(new long[][] { { 50L }, { 2L * Long.MIN_VALUE + 30L }, { -Long.MIN_VALUE + 40L } }), mvL.matrixMultiply(mvR));
        assertThrows(ArithmeticException.class, () -> mvL.matrixMultiplyExact(mvR));
        final LongMatrix mvSafeL = LongMatrix.wrap(new long[][] { { 0L, 5L }, { 0L, -3L } });
        assertEquals(LongMatrix.wrap(new long[][] { { 50L }, { -30L } }), mvSafeL.matrixMultiplyExact(mvR));

        // Lazy row allocation on row-0 overflow in LongMatrix.matrixMultiplyExact: 2000x2 * 2x2000 would be 32 MB if allocated upfront.
        final long[][] bigL = new long[2000][2];
        bigL[0][0] = Long.MAX_VALUE;
        bigL[0][1] = 1L;
        final long[][] bigR = new long[2][2000];
        bigR[0][0] = 2L;
        final LongMatrix lmBigL = LongMatrix.wrap(bigL);
        final LongMatrix lmBigR = LongMatrix.wrap(bigR);
        assertThrows(ArithmeticException.class, () -> lmBigL.matrixMultiplyExact(lmBigR)); // warm up
        if (threads != null) {
            final long alloc = allocatedBytes(threads, () -> assertThrows(ArithmeticException.class, () -> lmBigL.matrixMultiplyExact(lmBigR)));
            assertTrue(alloc < 2_000_000, "LongMatrix.matrixMultiplyExact allocated full O(M*N) result before row-0 overflow: " + alloc);
        }

        // 5. CharMatrix & IntMatrix & LongMatrix tiled sequential multiply (70 x 70) matches reference.
        final CharMatrix cA = CharMatrix.random(70, 70, new Random(21));
        final CharMatrix cB = CharMatrix.random(70, 70, new Random(22));
        assertEquals(under(ParallelMode.FORCE_OFF, () -> cA.matrixMultiply(cB)), under(ParallelMode.FORCE_ON, () -> cA.matrixMultiply(cB)));

        final IntMatrix iA = IntMatrix.random(70, 70, new Random(23));
        final IntMatrix iB = IntMatrix.random(70, 70, new Random(24));
        assertEquals(under(ParallelMode.FORCE_OFF, () -> iA.matrixMultiply(iB)), under(ParallelMode.FORCE_ON, () -> iA.matrixMultiply(iB)));
        assertEquals(under(ParallelMode.FORCE_OFF, () -> iA.matrixMultiplyWidened(iB)), under(ParallelMode.FORCE_ON, () -> iA.matrixMultiplyWidened(iB)));

        final LongMatrix lA = LongMatrix.random(70, 70, new Random(25));
        final LongMatrix lB = LongMatrix.random(70, 70, new Random(26));
        assertEquals(under(ParallelMode.FORCE_OFF, () -> lA.matrixMultiply(lB)), under(ParallelMode.FORCE_ON, () -> lA.matrixMultiply(lB)));

        // Small bounded LongMatrix exact tiled path (PRODUCT_CANNOT_OVERFLOW with dims >= 64).
        final long[][] smallL = new long[66][66];
        final long[][] smallR = new long[66][66];
        final Random sr = new Random(27);
        for (int i = 0; i < 66; i++) {
            for (int j = 0; j < 66; j++) {
                smallL[i][j] = sr.nextInt(100) - 50;
                smallR[i][j] = sr.nextInt(100) - 50;
            }
        }
        final LongMatrix lsA = LongMatrix.wrap(smallL);
        final LongMatrix lsB = LongMatrix.wrap(smallR);
        assertEquals(lsA.matrixMultiply(lsB), lsA.matrixMultiplyExact(lsB));

        // 6. The cache-blocked sequential kernels only run once the right-hand operand outgrows the cache (3 MiB for long,
        // 8 MiB for int; CharMatrix has no tiled kernel any more): below that the plain i-k-j loop measured up to 3x faster.
        // Gate both ways, then check the tiled kernels against a naive product on shapes that cross every tile edge.
        final long longTileBytes = 3L << 20;
        final long intTileBytes = 8L << 20;
        assertFalse(AbstractMatrix.shouldTileMatrixMultiply(300, 300, 300, 64, Integer.BYTES, intTileBytes));
        assertFalse(AbstractMatrix.shouldTileMatrixMultiply(64, 512, 2048, 64, Integer.BYTES, intTileBytes)); // 4 MiB: still slower
        assertFalse(AbstractMatrix.shouldTileMatrixMultiply(1000, 64, 1000, 64, Long.BYTES, longTileBytes));
        assertFalse(AbstractMatrix.shouldTileMatrixMultiply(63, 2048, 2048, 64, Long.BYTES, longTileBytes)); // too few rows for a tile
        assertTrue(AbstractMatrix.shouldTileMatrixMultiply(64, 512, 768, 64, Long.BYTES, longTileBytes));
        assertTrue(AbstractMatrix.shouldTileMatrixMultiply(128, 1024, 2048, 64, Integer.BYTES, intTileBytes));

        final Random tr = new Random(28);
        final int[][] tiL = new int[70][1030];
        final int[][] tiR = new int[1030][2050];
        fillRandom(tr, tiL);
        fillRandom(tr, tiR);
        assertTrue(AbstractMatrix.shouldTileMatrixMultiply(70, 1030, 2050, 64, Integer.BYTES, intTileBytes));
        final IntMatrix tiledInt = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(tiL).matrixMultiply(IntMatrix.wrap(tiR)));
        final LongMatrix tiledIntWidened = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(tiL).matrixMultiplyWidened(IntMatrix.wrap(tiR)));

        for (int i = 0; i < 70; i++) {
            final long[] ref = new long[2050];

            for (int k = 0; k < 1030; k++) {
                for (int j = 0; j < 2050; j++) {
                    ref[j] += (long) tiL[i][k] * tiR[k][j];
                }
            }

            for (int j = 0; j < 2050; j++) {
                assertEquals((int) ref[j], tiledInt.get(i, j), "tiled int (" + i + "," + j + ")");
                assertEquals(ref[j], tiledIntWidened.get(i, j), "tiled int widened (" + i + "," + j + ")");
            }
        }

        final char[][] tcL = new char[66][1030];
        final char[][] tcR = new char[1030][1540];
        for (final char[] row : tcL) {
            for (int j = 0; j < row.length; j++) {
                row[j] = (char) tr.nextInt(1 << 16);
            }
        }
        for (final char[] row : tcR) {
            for (int j = 0; j < row.length; j++) {
                row[j] = (char) tr.nextInt(1 << 16);
            }
        }
        // CharMatrix: the plain loop, now used at every size, on a shape that the removed tiled kernel used to take.
        final CharMatrix tiledChar = under(ParallelMode.FORCE_OFF, () -> CharMatrix.wrap(tcL).matrixMultiply(CharMatrix.wrap(tcR)));

        for (int i = 0; i < 66; i++) {
            final int[] ref = new int[1540];

            for (int k = 0; k < 1030; k++) {
                for (int j = 0; j < 1540; j++) {
                    ref[j] += tcL[i][k] * tcR[k][j];
                }
            }

            for (int j = 0; j < 1540; j++) {
                assertEquals((char) ref[j], tiledChar.get(i, j), "char (" + i + "," + j + ")");
            }
        }

        final long[][] tlL = new long[66][520];
        final long[][] tlR = new long[520][770];
        for (final long[] row : tlL) {
            for (int j = 0; j < row.length; j++) {
                row[j] = tr.nextInt(2001) - 1000;
            }
        }
        for (final long[] row : tlR) {
            for (int j = 0; j < row.length; j++) {
                row[j] = tr.nextInt(2001) - 1000;
            }
        }
        assertTrue(AbstractMatrix.shouldTileMatrixMultiply(66, 520, 770, 64, Long.BYTES, longTileBytes));
        final LongMatrix tiledLong = under(ParallelMode.FORCE_OFF, () -> LongMatrix.wrap(tlL).matrixMultiply(LongMatrix.wrap(tlR)));
        // Small magnitudes: the exact product takes the same tiled kernel (no checked operation could overflow).
        final LongMatrix tiledLongExact = LongMatrix.wrap(tlL).matrixMultiplyExact(LongMatrix.wrap(tlR));

        for (int i = 0; i < 66; i++) {
            final long[] ref = new long[770];

            for (int k = 0; k < 520; k++) {
                for (int j = 0; j < 770; j++) {
                    ref[j] += tlL[i][k] * tlR[k][j];
                }
            }

            for (int j = 0; j < 770; j++) {
                assertEquals(ref[j], tiledLong.get(i, j), "tiled long (" + i + "," + j + ")");
                assertEquals(ref[j], tiledLongExact.get(i, j), "tiled long exact (" + i + "," + j + ")");
            }
        }
    }

    private static void fillRandom(final Random random, final int[][] rows) {
        for (final int[] row : rows) {
            for (int j = 0; j < row.length; j++) {
                row[j] = random.nextInt();
            }
        }
    }

    /**
     * The new kernels must round exactly like the naive k-ascending loop. Values are compared with {@code floatToIntBits} /
     * {@code doubleToLongBits}, which keep {@code -0.0} distinct but treat every NaN alike: the sign and payload of a NaN that
     * two NaN operands produce depend on the JIT (the old kernel flipped it between interpreted and compiled code too), so a
     * raw-bit comparison could fail once either loop got compiled.
     */
    @Test
    void floatAndDoubleMultiplySingleColumnAndFourRowUnrolledPreserveBitExactIeee754() {
        final float[][] fLeftData = new float[9][5];
        final float[][] fRightData = new float[5][10];
        final float[][] fVecData = new float[5][1];
        final float[] fSpecials = { 0.0f, -0.0f, 1.25f, -3.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1e-20f, 1e20f };
        for (int i = 0; i < 9; i++) {
            for (int k = 0; k < 5; k++) {
                fLeftData[i][k] = fSpecials[(i * 5 + k) % fSpecials.length];
            }
        }
        for (int k = 0; k < 5; k++) {
            fVecData[k][0] = fSpecials[(k * 3 + 1) % fSpecials.length];
            for (int j = 0; j < 10; j++) {
                fRightData[k][j] = fSpecials[(k * 10 + j + 2) % fSpecials.length];
            }
        }
        final FloatMatrix fLeft = FloatMatrix.wrap(fLeftData);
        final FloatMatrix fRight = FloatMatrix.wrap(fRightData);
        final FloatMatrix fVec = FloatMatrix.wrap(fVecData);

        final FloatMatrix fProd = fLeft.matrixMultiply(fRight);
        for (int i = 0; i < 9; i++) {
            for (int j = 0; j < 10; j++) {
                float ref = 0.0f;
                for (int k = 0; k < 5; k++) {
                    ref += fLeftData[i][k] * fRightData[k][j];
                }
                assertEquals(Float.floatToIntBits(ref), Float.floatToIntBits(fProd.get(i, j)), "float (" + i + "," + j + ")");
            }
        }
        final FloatMatrix fVecProd = fLeft.matrixMultiply(fVec);
        for (int i = 0; i < 9; i++) {
            float ref = 0.0f;
            for (int k = 0; k < 5; k++) {
                ref += fLeftData[i][k] * fVecData[k][0];
            }
            assertEquals(Float.floatToIntBits(ref), Float.floatToIntBits(fVecProd.get(i, 0)), "float vec " + i);
        }

        final double[][] dLeftData = new double[9][5];
        final double[][] dRightData = new double[5][10];
        final double[][] dVecData = new double[5][1];
        final double[] dSpecials = { 0.0, -0.0, 1.25, -3.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e-100, 1e100 };
        for (int i = 0; i < 9; i++) {
            for (int k = 0; k < 5; k++) {
                dLeftData[i][k] = dSpecials[(i * 5 + k) % dSpecials.length];
            }
        }
        for (int k = 0; k < 5; k++) {
            dVecData[k][0] = dSpecials[(k * 3 + 1) % dSpecials.length];
            for (int j = 0; j < 10; j++) {
                dRightData[k][j] = dSpecials[(k * 10 + j + 2) % dSpecials.length];
            }
        }
        final DoubleMatrix dLeft = DoubleMatrix.wrap(dLeftData);
        final DoubleMatrix dRight = DoubleMatrix.wrap(dRightData);
        final DoubleMatrix dVec = DoubleMatrix.wrap(dVecData);

        final DoubleMatrix dProd = dLeft.matrixMultiply(dRight);
        for (int i = 0; i < 9; i++) {
            for (int j = 0; j < 10; j++) {
                double ref = 0.0;
                for (int k = 0; k < 5; k++) {
                    ref += dLeftData[i][k] * dRightData[k][j];
                }
                assertEquals(Double.doubleToLongBits(ref), Double.doubleToLongBits(dProd.get(i, j)), "double (" + i + "," + j + ")");
            }
        }
        final DoubleMatrix dVecProd = dLeft.matrixMultiply(dVec);
        for (int i = 0; i < 9; i++) {
            double ref = 0.0;
            for (int k = 0; k < 5; k++) {
                ref += dLeftData[i][k] * dVecData[k][0];
            }
            assertEquals(Double.doubleToLongBits(ref), Double.doubleToLongBits(dVecProd.get(i, 0)), "double vec " + i);
        }

        // Past 4096 float / 2048 double result columns the four-row unroll falls back to the plain row loop; 5 rows also leave
        // an unroll remainder on the narrower side of each boundary.
        final Random fr = new Random(29);
        for (final int width : new int[] { 4096, 4097 }) {
            final float[][] l = new float[5][3];
            final float[][] r = new float[3][width];
            for (final float[] row : l) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = fr.nextFloat() * 2 - 1;
                }
            }
            for (final float[] row : r) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = fr.nextFloat() * 1e3f;
                }
            }
            final FloatMatrix p = under(ParallelMode.FORCE_OFF, () -> FloatMatrix.wrap(l).matrixMultiply(FloatMatrix.wrap(r)));
            for (int i = 0; i < 5; i++) {
                for (int j = 0; j < width; j++) {
                    float ref = 0.0f;
                    for (int k = 0; k < 3; k++) {
                        ref += l[i][k] * r[k][j];
                    }
                    assertEquals(Float.floatToIntBits(ref), Float.floatToIntBits(p.get(i, j)), "float width " + width + " (" + i + "," + j + ")");
                }
            }
        }
        for (final int width : new int[] { 2048, 2049 }) {
            final double[][] l = new double[5][3];
            final double[][] r = new double[3][width];
            for (final double[] row : l) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = fr.nextDouble() * 2 - 1;
                }
            }
            for (final double[] row : r) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = fr.nextDouble() * 1e3;
                }
            }
            final DoubleMatrix p = under(ParallelMode.FORCE_OFF, () -> DoubleMatrix.wrap(l).matrixMultiply(DoubleMatrix.wrap(r)));
            for (int i = 0; i < 5; i++) {
                for (int j = 0; j < width; j++) {
                    double ref = 0.0;
                    for (int k = 0; k < 3; k++) {
                        ref += l[i][k] * r[k][j];
                    }
                    assertEquals(Double.doubleToLongBits(ref), Double.doubleToLongBits(p.get(i, j)), "double width " + width + " (" + i + "," + j + ")");
                }
            }
        }
    }

    @Test
    void selfSubtractionFastPathsHandleMinValuesAndDegenerateShapes() {
        final ByteMatrix by = ByteMatrix.wrap(new byte[][] { { Byte.MIN_VALUE, Byte.MAX_VALUE } });
        assertEquals(ByteMatrix.wrap(new byte[][] { { 0, 0 } }), by.subtract(by));
        assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), by.subtractWidened(by));
        assertEquals(ByteMatrix.wrap(new byte[][] { { 0, 0 } }), by.subtractExact(by));
        assertSame(ByteMatrix.empty(), ByteMatrix.empty().subtract(ByteMatrix.empty()));

        final CharMatrix cm = CharMatrix.wrap(new char[][] { { Character.MIN_VALUE, Character.MAX_VALUE } });
        assertEquals(CharMatrix.wrap(new char[][] { { 0, 0 } }), cm.subtract(cm));

        final ShortMatrix sm = ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE, Short.MAX_VALUE } });
        assertEquals(ShortMatrix.wrap(new short[][] { { 0, 0 } }), sm.subtract(sm));
        assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), sm.subtractWidened(sm));
        assertEquals(ShortMatrix.wrap(new short[][] { { 0, 0 } }), sm.subtractExact(sm));

        final IntMatrix im = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE } });
        assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), im.subtract(im));
        assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 } }), im.subtractWidened(im));
        assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), im.subtractExact(im));

        final LongMatrix lm = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, Long.MAX_VALUE } });
        assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 } }), lm.subtract(lm));
        assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 } }), lm.subtractExact(lm));
    }

    @Test
    void charMatrixUnseededRandomAndStringBuilderEscapingMatchAllCodeUnits() {
        final CharMatrix rnd = CharMatrix.random(8, 17);
        assertEquals(8, rnd.rowCount());
        assertEquals(17, rnd.columnCount());
        assertEquals(9, CharMatrix.randomRow(9).columnCount());

        final char[][] all = new char[256][256];
        for (int c = 0; c <= Character.MAX_VALUE; c++) {
            all[c >>> 8][c & 0xff] = (char) c;
        }
        final CharMatrix full = CharMatrix.wrap(all);
        final StringBuilder viaSb = new StringBuilder();
        full.appendTo(viaSb);
        final StringBuffer viaAppendable = new StringBuffer();
        full.appendTo(viaAppendable);
        assertEquals(viaAppendable.toString(), viaSb.toString());
    }

    @Test
    void rowAndColumnStreamToArrayFailFastBeforeAllocatingOnIncompatibleTargetAcrossAllNineTypes() {
        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();
        final IntMatrix tall = IntMatrix.wrap(new int[50_000][1]);
        final ObjIteratorEx<IntStream> it = (ObjIteratorEx<IntStream>) tall.rowStreams().iterator();

        if (threads != null) {
            // Warm up exception and lambda paths before measuring.
            final ObjIteratorEx<IntStream> warmup = (ObjIteratorEx<IntStream>) IntMatrix.wrap(new int[2][1]).rowStreams().iterator();
            assertThrows(ArrayStoreException.class, () -> warmup.toArray(new String[0]));
            assertThrows(ArrayStoreException.class, () -> it.toArray(new String[0]));
            final long alloc = allocatedBytes(threads, () -> assertThrows(ArrayStoreException.class, () -> it.toArray(new String[0])));
            assertTrue(alloc < 32_768, "rowStreams.toArray allocated too much before ArrayStoreException: " + alloc);
        } else {
            assertThrows(ArrayStoreException.class, () -> it.toArray(new String[0]));
        }
        assertEquals(50_000L, it.count());

        // The same fail-fast check for rowStreams (50,000 x 1) and columnStreams (1 x 50,000) of all nine matrix types: an
        // incompatible destination throws before a 50,000-element array is allocated, and consumes nothing.
        final Object[][] cases = { //
                { "boolean", (Supplier<Stream<?>>) () -> BooleanMatrix.wrap(new boolean[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> BooleanMatrix.wrap(new boolean[1][50_000]).columnStreams() },
                { "byte", (Supplier<Stream<?>>) () -> ByteMatrix.wrap(new byte[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> ByteMatrix.wrap(new byte[1][50_000]).columnStreams() },
                { "char", (Supplier<Stream<?>>) () -> CharMatrix.wrap(new char[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> CharMatrix.wrap(new char[1][50_000]).columnStreams() },
                { "short", (Supplier<Stream<?>>) () -> ShortMatrix.wrap(new short[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> ShortMatrix.wrap(new short[1][50_000]).columnStreams() },
                { "int", (Supplier<Stream<?>>) () -> IntMatrix.wrap(new int[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> IntMatrix.wrap(new int[1][50_000]).columnStreams() },
                { "long", (Supplier<Stream<?>>) () -> LongMatrix.wrap(new long[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> LongMatrix.wrap(new long[1][50_000]).columnStreams() },
                { "float", (Supplier<Stream<?>>) () -> FloatMatrix.wrap(new float[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> FloatMatrix.wrap(new float[1][50_000]).columnStreams() },
                { "double", (Supplier<Stream<?>>) () -> DoubleMatrix.wrap(new double[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> DoubleMatrix.wrap(new double[1][50_000]).columnStreams() },
                { "Matrix", (Supplier<Stream<?>>) () -> Matrix.wrap(new Integer[50_000][1]).rowStreams(),
                        (Supplier<Stream<?>>) () -> Matrix.wrap(new Integer[1][50_000]).columnStreams() } };

        for (final Object[] c : cases) {
            for (int side = 1; side <= 2; side++) {
                final String label = c[0] + (side == 1 ? " rowStreams" : " columnStreams");
                final Supplier<Stream<?>> streams = (Supplier<Stream<?>>) c[side];
                final ObjIteratorEx<?> warm = (ObjIteratorEx<?>) streams.get().iterator();
                assertThrows(ArrayStoreException.class, () -> warm.toArray(new String[0]), label);
                final ObjIteratorEx<?> target = (ObjIteratorEx<?>) streams.get().iterator();

                if (threads != null) {
                    final long alloc = allocatedBytes(threads, () -> assertThrows(ArrayStoreException.class, () -> target.toArray(new String[0])));
                    assertTrue(alloc < 32_768, label + ".toArray allocated too much before ArrayStoreException: " + alloc);
                } else {
                    assertThrows(ArrayStoreException.class, () -> target.toArray(new String[0]), label);
                }

                assertEquals(50_000L, target.count(), label + " consumed elements before throwing");
            }
        }

        // Also verify concrete subclass array acceptance (probing first element rather than rejecting subclasses).
        final IntStream sample = IntMatrix.wrap(new int[][] { { 1 } }).rowStreams().findFirst().orElseThrow();
        final IntStream[] typedSubArray = (IntStream[]) Array.newInstance(sample.getClass(), 0);
        final IntStream[] out = ((ObjIteratorEx<IntStream>) IntMatrix.wrap(new int[][] { { 1 }, { 2 } }).rowStreams().iterator()).toArray(typedSubArray);
        assertEquals(2, out.length);
        assertArrayEquals(new int[] { 1 }, out[0].toArray());
        assertArrayEquals(new int[] { 2 }, out[1].toArray());
    }

    @Test
    void repeatReshapeStackAndZeroByZeroZipFastPathsMatchContracts() {
        // repeatElements across inline (<= 8) and Arrays.fill (> 8) thresholds & repeatMatrix across row/col repeats.
        final IntMatrix m2x3 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
        for (final int rr : new int[] { 1, 3 }) {
            for (final int cr : new int[] { 1, 2, 8, 9, 17 }) {
                final IntMatrix repElem = m2x3.repeatElements(rr, cr);
                assertEquals(2 * rr, repElem.rowCount());
                assertEquals(3 * cr, repElem.columnCount());
                for (int i = 0; i < 2 * rr; i++) {
                    for (int j = 0; j < 3 * cr; j++) {
                        assertEquals(m2x3.get(i / rr, j / cr), repElem.get(i, j));
                    }
                }
                final IntMatrix repMat = m2x3.repeatMatrix(rr, cr);
                assertEquals(2 * rr, repMat.rowCount());
                assertEquals(3 * cr, repMat.columnCount());
                for (int i = 0; i < 2 * rr; i++) {
                    for (int j = 0; j < 3 * cr; j++) {
                        assertEquals(m2x3.get(i % 2, j % 3), repMat.get(i, j));
                    }
                }
            }
        }

        // reshapeAndPad same-shape & same-column-count fast paths (LongMatrix & DoubleMatrix & Matrix).
        final LongMatrix lm = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
        final LongMatrix lmSame = lm.reshapeAndPad(2, 2);
        assertEquals(lm, lmSame);
        assertNotSame(lm.rowView(0), lmSame.rowView(0));
        assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 0L, 0L } }), lm.reshapeAndPad(3, 2));

        final DoubleMatrix dm = DoubleMatrix.from(new float[][] { { 1.5f, -2.5f } });
        assertEquals(DoubleMatrix.wrap(new double[][] { { 1.5, -2.5 } }), dm);
        assertEquals(DoubleMatrix.wrap(new double[][] { { 1.5, -2.5 }, { 0.0, 0.0 } }), dm.reshapeAndPad(2, 2));

        // Matrix<T>: the same-shape fast path returns an independent copy with the element type kept, and relayouts copy
        // runs that straddle source rows (2-element source rows into 3-column rows, padded with null).
        final Matrix<String> om = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
        final Matrix<String> omSame = om.reshapeAndPad(2, 2);
        assertEquals(om, omSame);
        assertNotSame(om.rowView(0), omSame.rowView(0));
        assertEquals(String.class, omSame.elementType());
        assertEquals(Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", null, null } }), om.reshapeAndPad(2, 3));
        final Matrix<Integer> omTall = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
        assertEquals(Matrix.wrap(new Integer[][] { { 1, 2, 3, 4, 5, 6 } }), omTall.reshapeAndPad(1, 6));

        // stackHorizontally with zero-column operands & Matrices.stackCompatibleStorage on R x 0 shapes.
        final IntMatrix r3x0 = IntMatrix.wrap(new int[3][0]);
        final IntMatrix r3x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
        assertEquals(r3x2, r3x0.stackHorizontally(r3x2));
        assertEquals(r3x2, r3x2.stackHorizontally(r3x0));
        final IntMatrix hStacked0 = Matrices.stackHorizontally(List.of(r3x0, r3x0));
        assertEquals(3, hStacked0.rowCount());
        assertEquals(0, hStacked0.columnCount());
        assertNotSame(hStacked0.rowView(0), hStacked0.rowView(1));
        final IntMatrix vStacked0 = Matrices.stackVertically(List.of(r3x0, r3x0));
        assertEquals(6, vStacked0.rowCount());
        assertEquals(0, vStacked0.columnCount());
        assertNotSame(vStacked0.rowView(0), vStacked0.rowView(5));

        // 0 x 0 primitive zip short-circuits return shared empty singletons.
        assertSame(ByteMatrix.empty(), Matrices.zip(List.of(ByteMatrix.empty(), ByteMatrix.empty()), (x, y) -> x));
        assertSame(IntMatrix.empty(), Matrices.zipToInt(ByteMatrix.empty(), ByteMatrix.empty(), (x, y) -> x + y));
        assertSame(IntMatrix.empty(), Matrices.zip(List.of(IntMatrix.empty(), IntMatrix.empty()), Integer::sum));
        assertSame(LongMatrix.empty(), Matrices.zipToLong(IntMatrix.empty(), IntMatrix.empty(), (x, y) -> (long) x + y));
        assertSame(LongMatrix.empty(), Matrices.zip(List.of(LongMatrix.empty(), LongMatrix.empty()), Long::sum));
        assertSame(DoubleMatrix.empty(), Matrices.zipToDouble(LongMatrix.empty(), LongMatrix.empty(), (x, y) -> (double) x + y));
        assertSame(DoubleMatrix.empty(), Matrices.zip(List.of(DoubleMatrix.empty(), DoubleMatrix.empty()), Double::sum));
    }

    // ---- 5. Follow-up review fixes ----

    @Test
    @SuppressWarnings("unchecked")
    void mapIndicesIteratorToArrayFillsSizesAndReportsFailuresLikeRepeatedNext() {
        // Too small: a new array of the destination's runtime type; larger: filled in place with a null after the last value.
        final ObjIteratorEx<Integer> small = (ObjIteratorEx<Integer>) Matrices.mapIndices(2, 3, (i, j) -> i * 10 + j, false).iterator();
        small.advance(1);
        final Number[] grown = small.toArray(new Number[2]);
        assertEquals(Number[].class, grown.getClass());
        assertArrayEquals(new Number[] { 1, 2, 10, 11, 12 }, grown);
        assertFalse(small.hasNext());

        final ObjIteratorEx<Integer> roomy = (ObjIteratorEx<Integer>) Matrices.mapIndices(1, 2, (i, j) -> j, false).iterator();
        final Object[] dest = { "x", "x", "x", "x" };
        assertSame(dest, roomy.toArray(dest));
        assertArrayEquals(new Object[] { 0, 1, null, "x" }, dest);

        // A failing mapper: the values mapped before it are already in the destination, and the iterator is left just past
        // the failing position, as repeated next() calls would leave it.
        final ObjIteratorEx<Integer> failing = (ObjIteratorEx<Integer>) Matrices.mapIndices(2, 2, (i, j) -> {
            if (i == 1 && j == 0) {
                throw new IllegalStateException("boom");
            }

            return i * 10 + j;
        }, false).iterator();
        final Object[] partial = { "x", "x", "x", "x" };
        assertThrows(IllegalStateException.class, () -> failing.toArray(partial));
        assertArrayEquals(new Object[] { 0, 1, "x", "x" }, partial);
        assertEquals(11, failing.next());
        assertFalse(failing.hasNext());

        // An incompatible destination: same rule, the value that could not be stored is consumed.
        final ObjIteratorEx<Object> mixed = (ObjIteratorEx<Object>) (ObjIteratorEx<?>) Matrices.mapIndices(1, 3, (i, j) -> j == 1 ? (Object) "s" : j, false)
                .iterator();
        final Integer[] ints = new Integer[3];
        assertThrows(ArrayStoreException.class, () -> mixed.toArray(ints));
        assertEquals(0, ints[0]);
        assertEquals(2, mixed.next());
        assertFalse(mixed.hasNext());

        // A null destination: nothing consumed.
        final ObjIteratorEx<Integer> nul = (ObjIteratorEx<Integer>) Matrices.mapIndices(1, 2, (i, j) -> j, false).iterator();
        assertThrows(NullPointerException.class, () -> nul.toArray((Integer[]) null));
        assertEquals(0, nul.next());
    }

    @Test
    void newMatrixArrayAllocatesIndependentTypedRowsOnBothAllocationPaths() {
        // rowCount >= columnCount allocates row by row (the multi-dimensional native call was ~7x slower for many short rows);
        // fewer, longer rows keep the single native call. Both give exact runtime types and identity-distinct rows.
        for (final int[] shape : new int[][] { { 500, 2 }, { 3, 3 }, { 2, 500 }, { 1, 0 }, { 40, 0 }, { 0, 5 }, { 0, 0 } }) {
            final Integer[][] rows = Matrices.newMatrixArray(shape[0], shape[1], int.class);
            assertEquals(Integer[][].class, rows.getClass(), Arrays.toString(shape));
            assertEquals(shape[0], rows.length);

            final Set<Object> distinct = Collections.newSetFromMap(new IdentityHashMap<>());

            for (final Integer[] row : rows) {
                assertEquals(Integer[].class, row.getClass());
                assertEquals(shape[1], row.length);
                assertTrue(distinct.add(row), "shared row in " + Arrays.toString(shape));
            }
        }

        // An array element type works on both paths, and more than 255 dimensions is rejected on both.
        assertEquals(int[][][].class, Matrices.newMatrixArray(4, 2, int[].class).getClass());
        assertEquals(int[][][].class, Matrices.newMatrixArray(2, 4, int[].class).getClass());
        final Class<?> dims254 = Array.newInstance(Integer.class, new int[254]).getClass();
        assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(4, 2, dims254));
        assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(2, 4, dims254));
    }

    @Test
    void matrixTransposeAndRotationsMatchReferenceOnUntiledAndTiledShapes() {
        // Untiled: an axis below TRANSPOSE_TILE_MIN_SIDE, or both axes below TRANSPOSE_TILE_THRESHOLD.
        assertFalse(AbstractMatrix.shouldTileTranspose(100_000, 2));
        assertFalse(AbstractMatrix.shouldTileTranspose(3, 100_000));
        assertFalse(AbstractMatrix.shouldTileTranspose(63, 63));
        assertTrue(AbstractMatrix.shouldTileTranspose(4, 64));
        assertTrue(AbstractMatrix.shouldTileTranspose(64, 4));

        for (final int[] shape : new int[][] { { 2, 300 }, { 300, 2 }, { 3, 70 }, { 70, 3 }, { 4, 70 }, { 70, 4 }, { 5, 5 }, { 65, 66 } }) {
            final int rows = shape[0];
            final int cols = shape[1];
            final Integer[][] data = new Integer[rows][cols];

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    data[i][j] = i * 1000 + j;
                }
            }

            final Matrix<Integer> m = Matrix.wrap(data);
            final Matrix<Integer> t = m.transpose();
            final Matrix<Integer> r90 = m.rotate90();
            final Matrix<Integer> r270 = m.rotate270();
            final IntMatrix im = IntMatrix.wrap(unboxRows(data));
            final IntMatrix it = im.transpose();
            final IntMatrix ir90 = im.rotate90();
            final IntMatrix ir270 = im.rotate270();

            for (int i = 0; i < cols; i++) {
                for (int j = 0; j < rows; j++) {
                    final String at = Arrays.toString(shape) + " (" + i + "," + j + ")";
                    assertEquals(data[j][i], t.get(i, j), "transpose " + at);
                    assertEquals(data[rows - 1 - j][i], r90.get(i, j), "rotate90 " + at);
                    assertEquals(data[j][cols - 1 - i], r270.get(i, j), "rotate270 " + at);
                    assertEquals((int) data[j][i], it.get(i, j), "int transpose " + at);
                    assertEquals((int) data[rows - 1 - j][i], ir90.get(i, j), "int rotate90 " + at);
                    assertEquals((int) data[j][cols - 1 - i], ir270.get(i, j), "int rotate270 " + at);
                }
            }
        }
    }

    private static int[][] unboxRows(final Integer[][] data) {
        final int[][] result = new int[data.length][];

        for (int i = 0; i < data.length; i++) {
            result[i] = new int[data[i].length];

            for (int j = 0; j < data[i].length; j++) {
                result[i][j] = data[i][j];
            }
        }

        return result;
    }

    @Test
    void matrixHashCodeOfZeroColumnShapesMatchesDeepHashAndEqualsContract() {
        for (final int rows : new int[] { 1, 2, 3, 31, 32, 1000, 123_457 }) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[rows][0]);
            assertEquals(Arrays.deepHashCode(new String[rows][0]), m.hashCode(), "rows=" + rows);
            assertEquals(Matrix.wrap(Integer.class, new Integer[rows][0]).hashCode(), m.hashCode());
        }
    }

    @Test
    void staticForEachIndicesInParallelVisitsEveryPositionExactlyOnce() {
        for (final int[] region : new int[][] { { 0, 3, 0, 5000 }, { 0, 5000, 0, 3 }, { 2, 4, 7, 9000 }, { 1, 2, 0, 1 }, { 0, 1, 0, 2 }, { 5, 5, 0, 10 },
                { 0, 300, 0, 300 } }) {
            final int rows = region[1] - region[0];
            final int cols = region[3] - region[2];
            final AtomicIntegerArray visits = new AtomicIntegerArray(Math.max(1, rows * cols));

            Matrices.forEachIndices(region[0], region[1], region[2], region[3], (i, j) -> visits.incrementAndGet((i - region[0]) * cols + (j - region[2])),
                    true);

            for (int k = 0; k < rows * cols; k++) {
                assertEquals(1, visits.get(k), Arrays.toString(region) + " cell " + k);
            }
        }

        // Checked exceptions propagate unwrapped from the parallel blocks.
        assertThrows(java.io.IOException.class, () -> Matrices.forEachIndices(3, 5000, (i, j) -> {
            if (i == 2 && j == 4999) {
                throw new java.io.IOException("x");
            }
        }, true));
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void fiveArgZipNamesTheOffendingInputOrTheDimensionLimitForAnOverDeepInputElementType() throws Exception {
        final Class<?> dims255 = Array.newInstance(Integer.class, new int[255]).getClass();
        final Collection inputs = List.of(Matrix.wrap(new Integer[][] { { 1 } }), Matrix.wrap(new Integer[][] { { 2 } }));

        // Non-empty inputs: the assignability check names the first input.
        final IllegalArgumentException named = assertThrows(IllegalArgumentException.class,
                () -> Matrices.zip(inputs, (Throwables.Function) v -> v, false, dims255, Object.class));
        assertTrue(named.getMessage() != null && named.getMessage().contains("coll[0]"), named.getMessage());

        // Empty inputs constrain no element type, so the dimension check reports it, with a message (the JVM's has none).
        final Collection empties = List.of(Matrix.empty(Integer.class).resize(0, 3), Matrix.empty(Integer.class).resize(0, 3));
        final IllegalArgumentException dims = assertThrows(IllegalArgumentException.class,
                () -> Matrices.zip(empties, (Throwables.Function) v -> v, false, dims255, null));
        assertTrue(dims.getMessage() != null && dims.getMessage().contains("255"), dims.getMessage());
    }

    @Test
    void sequentialCollectionFoldsAboveTheHoistLimitMatchANaiveFoldOnWideShapes() {
        final int count = Matrices.MAX_HOISTED_FOLD_INPUTS + 76;
        final Random random = new Random(31);
        final List<IntMatrix> ints = new ArrayList<>();

        for (int k = 0; k < count; k++) {
            ints.add(IntMatrix.random(3, 40, random));
        }

        final IntMatrix folded = under(ParallelMode.FORCE_OFF, () -> Matrices.zip(ints, (x, y) -> x * 31 + y));
        final LongMatrix hashed = under(ParallelMode.FORCE_OFF, () -> Matrices.zipToLong(ints, v -> {
            long h = 17;

            for (final int x : v) {
                h = h * 1_000_003 + x;
            }

            return h;
        }, true));

        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 40; j++) {
                int expected = ints.get(0).get(i, j);
                long expectedHash = 17;

                for (int k = 0; k < count; k++) {
                    if (k > 0) {
                        expected = expected * 31 + ints.get(k).get(i, j);
                    }

                    expectedHash = expectedHash * 1_000_003 + ints.get(k).get(i, j);
                }

                assertEquals(expected, folded.get(i, j), "zip (" + i + "," + j + ")");
                assertEquals(expectedHash, hashed.get(i, j), "zipToLong (" + i + "," + j + ")");
            }
        }
    }

    @Test
    void booleanCountTrueAndBoxedMatchSequentialAroundTheirAutoThresholds() {
        final Random random = new Random(32);

        for (final int[] shape : new int[][] { { 91, 91 }, { 300, 300 }, { 800, 800 } }) {
            final BooleanMatrix m = BooleanMatrix.random(shape[0], shape[1], random);
            final long sequential = under(ParallelMode.FORCE_OFF, m::countTrue);
            assertEquals(sequential, (long) under(ParallelMode.AUTO, m::countTrue), Arrays.toString(shape));
            assertEquals(sequential, (long) under(ParallelMode.FORCE_ON, m::countTrue), Arrays.toString(shape));
            assertEquals(under(ParallelMode.FORCE_OFF, m::boxed), under(ParallelMode.AUTO, m::boxed), Arrays.toString(shape));
        }
    }

    // ---- 6. Second follow-up: memory bounds ----

    @Test
    @SuppressWarnings("unchecked")
    void wideObjectRowsAreFlattenedWithoutATemporaryRowCopy() {
        final int width = 100_000;
        final Integer[][] row = new Integer[1][width];

        for (int j = 0; j < width; j++) {
            row[0][j] = j & 0x7f;
        }

        final Matrix<Integer> wide = Matrix.wrap(row);
        assertEquals(Arrays.asList(row[0]), wide.flatten());
        final ObjIteratorEx<Integer> it = (ObjIteratorEx<Integer>) wide.rowMajorStream().iterator();
        assertEquals(Arrays.asList(row[0]), it.toList());

        // Rows wider than MAX_BULK_ADD_ROW_LENGTH are added element by element: ArrayList.addAll would first copy the whole
        // row, so each call may allocate the result list (one reference array of the width) but not a second one.
        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        if (threads != null) {
            final long refs = allocatedBytes(threads, () -> new Object[width].hashCode());
            wide.flatten(); // warm up
            final long flattenBytes = allocatedBytes(threads, wide::flatten);
            final long toListBytes = allocatedBytes(threads, () -> ((ObjIteratorEx<Integer>) wide.rowMajorStream().iterator()).toList());
            assertTrue(flattenBytes < refs + refs / 2, "flatten allocated " + flattenBytes + " bytes for a " + refs + "-byte result");
            assertTrue(toListBytes < refs + refs / 2, "toList allocated " + toListBytes + " bytes for a " + refs + "-byte result");
        }
    }

    @Test
    void longMatrixVectorProductsPackTheColumnInBoundedChunks() {
        // Inner dimension past MATRIX_VECTOR_CHUNK (65,536), so the column is packed in several chunks, each added to the
        // running sums in ascending k order.
        final int inner = 150_000;
        final long[][] left = new long[3][inner];
        final long[][] right = new long[inner][1];
        final Random random = new Random(41);

        for (int k = 0; k < inner; k++) {
            for (int i = 0; i < 3; i++) {
                left[i][k] = random.nextInt(2001) - 1000;
            }

            right[k][0] = random.nextInt(2001) - 1000;
        }

        final long[] expected = new long[3];

        for (int i = 0; i < 3; i++) {
            for (int k = 0; k < inner; k++) {
                expected[i] += left[i][k] * right[k][0];
            }
        }

        final LongMatrix l = LongMatrix.wrap(left);
        final LongMatrix r = LongMatrix.wrap(right);

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            final LongMatrix product = under(mode, () -> l.matrixMultiply(r));
            final LongMatrix exact = under(mode, () -> l.matrixMultiplyExact(r));

            for (int i = 0; i < 3; i++) {
                assertEquals(expected[i], product.get(i, 0), mode + " multiply row " + i);
                assertEquals(expected[i], exact.get(i, 0), mode + " exact row " + i);
            }
        }

        // The checked path (a product that may overflow) reads the column in place and still reports overflow.
        right[inner - 1][0] = Long.MAX_VALUE;
        left[2][inner - 1] = 2;
        assertThrows(ArithmeticException.class, () -> l.matrixMultiplyExact(LongMatrix.wrap(right)));

        // Temporary memory is one chunk, not a copy of the column.
        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        if (threads != null) {
            right[inner - 1][0] = 1;
            left[2][inner - 1] = 1;
            final LongMatrix r2 = LongMatrix.wrap(right);
            l.matrixMultiply(r2); // warm up
            final long column = allocatedBytes(threads, () -> new long[inner].hashCode());
            final long multiplyBytes = allocatedBytes(threads, () -> under(ParallelMode.FORCE_OFF, () -> l.matrixMultiply(r2)));
            final long exactBytes = allocatedBytes(threads, () -> l.matrixMultiplyExact(r2));
            assertTrue(multiplyBytes < column / 2, "matrixMultiply allocated " + multiplyBytes + " bytes; a column copy is " + column);
            assertTrue(exactBytes < column / 2, "matrixMultiplyExact allocated " + exactBytes + " bytes; a column copy is " + column);
        }
    }

    @Test
    void appendToNeverGrowsABuilderSizedForTheExactRendering() {
        // Every element renders as one character, so the rendering is exactly 3 * elementCount + rowCount - 1 characters:
        // a builder with that capacity must not grow.
        final Object[][] cases = { { IntMatrix.wrap(new int[1][100_000]), 300_000 }, { IntMatrix.wrap(new int[3][2]), 20 },
                { LongMatrix.wrap(new long[2][5]), 31 }, { ShortMatrix.wrap(new short[4][3]), 39 }, { ByteMatrix.wrap(new byte[2][2]), 13 },
                // N x 0: every row renders as "[]", so 3 * rowCount - 1 characters.
                { IntMatrix.wrap(new int[2][0]), 5 }, { DoubleMatrix.wrap(new double[1000][0]), 2999 } };

        for (final Object[] c : cases) {
            final AbstractMatrix<?, ?, ?, ?, ?> m = (AbstractMatrix<?, ?, ?, ?, ?>) c[0];
            final int length = (Integer) c[1];
            final StringBuilder sb = new StringBuilder(length);
            m.appendTo(sb);
            assertEquals(length, sb.length(), m.rowCount() + " x " + m.columnCount());
            assertEquals(length, sb.capacity(), m.rowCount() + " x " + m.columnCount() + " grew the builder");
        }

        // A generic element can render as "", so only brackets, separators and line breaks are certain:
        // 2 * elementCount + rowCount - 1 characters, exactly, for empty strings.
        final String[][] wideEmpty = new String[1][100_000];
        final String[][] smallEmpty = new String[3][4];
        Arrays.fill(wideEmpty[0], "");
        for (final String[] row : smallEmpty) {
            Arrays.fill(row, "");
        }

        for (final Object[] c : new Object[][] { { Matrix.wrap(String.class, wideEmpty), 200_000 }, { Matrix.wrap(String.class, smallEmpty), 26 },
                { Matrix.wrap(String.class, new String[1000][0]), 2999 } }) {
            final Matrix<?> m = (Matrix<?>) c[0];
            final int length = (Integer) c[1];
            final StringBuilder sb = new StringBuilder(length);
            m.appendTo(sb);
            assertEquals(length, sb.length(), "String " + m.rowCount() + " x " + m.columnCount());
            assertEquals(length, sb.capacity(), "String " + m.rowCount() + " x " + m.columnCount() + " grew the builder");
        }

        // The bound is the exact minimum, not merely a safe one: rendering a minimum-width matrix into an empty builder
        // reserves exactly the final length in one step (ensureCapacity grants exactly what is asked above 34 characters), so
        // an undercount anywhere, such as ignoring the "[]" of zero-column rows, shows up as growth.
        final String[][] tallEmpty = new String[40][3];
        for (final String[] row : tallEmpty) {
            Arrays.fill(row, "");
        }

        for (final AbstractMatrix<?, ?, ?, ?, ?> m : new AbstractMatrix<?, ?, ?, ?, ?>[] { IntMatrix.wrap(new int[1][100_000]), IntMatrix.wrap(new int[1000][0]),
                LongMatrix.wrap(new long[20][5]), CharMatrix.wrap(new char[1000][0]), Matrix.wrap(String.class, new String[1000][0]),
                Matrix.wrap(String.class, wideEmpty), Matrix.wrap(String.class, tallEmpty) }) {
            final StringBuilder sb = new StringBuilder();
            m.appendTo(sb);
            assertTrue(sb.length() > 34, "case too small to pin the bound");
            assertEquals(sb.length(), sb.capacity(), m.rowCount() + " x " + m.columnCount() + " (" + m.getClass().getSimpleName() + ")");
        }
    }

    @Test
    void newMatrixArrayRejectsAnOverDeepTypeBeforeAllocatingAnything() {
        // Huge extents: had a row been allocated first, this would be OutOfMemoryError instead.
        final Class<?> dims254 = Array.newInstance(Integer.class, new int[254]).getClass();
        final IllegalArgumentException rowsFirst = assertThrows(IllegalArgumentException.class,
                () -> Matrices.newMatrixArray(Integer.MAX_VALUE, Integer.MAX_VALUE, dims254));
        assertTrue(rowsFirst.getMessage() != null && rowsFirst.getMessage().contains("255"), rowsFirst.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(Integer.MAX_VALUE, 1, dims254));
        assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(1, Integer.MAX_VALUE, dims254));
        // 253 dimensions plus the two of the matrix is exactly the limit.
        final Class<?> dims253 = Array.newInstance(Integer.class, new int[253]).getClass();
        assertEquals(2, Matrices.newMatrixArray(2, 1, dims253).length);
    }

    @Test
    @SuppressWarnings("unchecked")
    void mapIndicesBulkOperationsReportAnEarlyMapperFailureOnAHugeGridBeforeAllocating() {
        final IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ((ObjIteratorEx<Object>) Matrices.mapIndices(1, 30_000_000, (i, j) -> {
                    throw new IllegalStateException("mapper failed at " + j);
                }, false).iterator()).toList());
        assertEquals("mapper failed at 0", failure.getMessage());

        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        if (threads != null) {
            final long bytes = allocatedBytes(threads,
                    () -> assertThrows(IllegalStateException.class, () -> ((ObjIteratorEx<Object>) Matrices.mapIndices(1, 30_000_000, (i, j) -> {
                        throw new IllegalStateException("x");
                    }, false).iterator()).toList()));
            assertTrue(bytes < 4_000_000, "toList reserved " + bytes + " bytes before the first mapper call");

            final long intBytes = allocatedBytes(threads, () -> assertThrows(IllegalStateException.class,
                    () -> ((IntIteratorEx) Matrices.mapIndicesToInt(1, 30_000_000, (i, j) -> {
                        throw new IllegalStateException("x");
                    }, false).iterator()).toArray()));
            assertTrue(intBytes < 4_000_000, "int toArray reserved " + intBytes + " bytes before the first mapper call");

            final long arrayBytes = allocatedBytes(threads, () -> assertThrows(IllegalStateException.class,
                    () -> ((ObjIteratorEx<Object>) Matrices.mapIndices(1, 30_000_000, (i, j) -> {
                        throw new IllegalStateException("x");
                    }, false).iterator()).toArray(new Object[0])));
            assertTrue(arrayBytes < 4_000_000, "toArray(A[]) reserved " + arrayBytes + " bytes before the first mapper call");
        }

        // A successful call far above the old 65,536-element initial-capacity cap allocates the result once, at its exact size:
        // the capped list grew 65,536 -> 98,304 -> 147,456 -> 221,184 elements, about 2.6 result arrays in all, and ran an
        // 8,000,000-element mapping out of a heap that holds the exact-size result.
        final int above = 200_000;
        final List<Object> mapped = ((ObjIteratorEx<Object>) (Object) Matrices.mapIndices(1, above, (i, j) -> Boolean.TRUE, false).iterator()).toList();
        assertEquals(above, mapped.size());

        if (threads != null) {
            final long refs = allocatedBytes(threads, () -> new Object[above].hashCode());
            final long iteratorBytes = allocatedBytes(threads,
                    () -> ((ObjIteratorEx<Object>) (Object) Matrices.mapIndices(1, above, (i, j) -> Boolean.TRUE, false).iterator()).toList());
            final long streamBytes = allocatedBytes(threads, () -> Matrices.mapIndices(1, above, (i, j) -> Boolean.TRUE, false).toList());
            assertTrue(iteratorBytes < refs + refs / 4, "iterator toList allocated " + iteratorBytes + " bytes for a " + refs + "-byte result");
            assertTrue(streamBytes < refs + refs / 4, "Stream.toList allocated " + streamBytes + " bytes for a " + refs + "-byte result");
        }

        // A successful call still allocates the result at its exact size (no growth from a smaller initial capacity).
        assertEquals(List.of(0, 1, 2, 10, 11, 12), ((ObjIteratorEx<Integer>) Matrices.mapIndices(2, 3, (i, j) -> i * 10 + j, false).iterator()).toList());
        assertArrayEquals(new int[] { 0, 1, 2, 10, 11, 12 }, ((IntIteratorEx) Matrices.mapIndicesToInt(2, 3, (i, j) -> i * 10 + j, false).iterator()).toArray());
        assertArrayEquals(new int[0], ((IntIteratorEx) Matrices.mapIndicesToInt(0, 3, (i, j) -> i, false).iterator()).toArray());
    }

    /**
     * A mapper that calls {@code hasNext()} on the iterator driving it gets the same answers from the bulk operations as from
     * repeated {@code next()} calls: the cursor is published before each mapper call.
     */
    @Test
    @SuppressWarnings({ "unchecked", "rawtypes" })
    void mapIndicesBulkOperationsPublishTheCursorBeforeEachMapperCall() {
        final java.util.Iterator[] self = new java.util.Iterator[1];
        final Throwables.IntBiFunction<Boolean, RuntimeException> sees = (i, j) -> self[0].hasNext();
        final Throwables.IntBinaryOperator<RuntimeException> seesInt = (i, j) -> self[0].hasNext() ? 1 : 0;

        final ObjIteratorEx<Boolean> viaNext = (ObjIteratorEx<Boolean>) (Object) Matrices.mapIndices(1, 3, sees, false).iterator();
        self[0] = viaNext;
        final List<Boolean> expected = List.of(viaNext.next(), viaNext.next(), viaNext.next());
        assertEquals(List.of(true, true, false), expected);

        final ObjIteratorEx<Boolean> list = (ObjIteratorEx<Boolean>) (Object) Matrices.mapIndices(1, 3, sees, false).iterator();
        self[0] = list;
        assertEquals(expected, list.toList());

        final ObjIteratorEx<Boolean> array = (ObjIteratorEx<Boolean>) (Object) Matrices.mapIndices(1, 3, sees, false).iterator();
        self[0] = array;
        assertArrayEquals(expected.toArray(), array.toArray(new Boolean[0]));

        final IntIteratorEx ints = (IntIteratorEx) Matrices.mapIndicesToInt(1, 3, seesInt, false).iterator();
        self[0] = ints;
        assertArrayEquals(new int[] { 1, 1, 0 }, ints.toArray());
    }
}
