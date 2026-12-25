/*
 * Copyright (C) 2024 HaiYang Li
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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.Serializable;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.UndeclaredThrowableException;
import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.AbstractCollection;
import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.exception.UncheckedInterruptedException;
import com.landawn.abacus.util.IntIterator;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Profiler;
import com.landawn.abacus.util.Sheet;
import com.landawn.abacus.util.Strings;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.stream.ByteStream;
import com.landawn.abacus.util.stream.Collectors;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class MatricesTest extends MatrixTestSupport {

    private static final String VOID_ELEMENT_TYPE_MESSAGE = "Element type cannot be void.class";

    private ByteMatrix byteMatrix1;
    private ByteMatrix byteMatrix2;
    private ByteMatrix byteMatrix3;

    private IntMatrix intMatrix1;
    private IntMatrix intMatrix2;
    private IntMatrix intMatrix3;

    private LongMatrix longMatrix1;
    private LongMatrix longMatrix2;
    private LongMatrix longMatrix3;

    private DoubleMatrix doubleMatrix1;
    private DoubleMatrix doubleMatrix2;
    private DoubleMatrix doubleMatrix3;

    private Matrix<String> stringMatrix1;
    private Matrix<String> stringMatrix2;
    private Matrix<String> stringMatrix3;

    @BeforeEach
    public void setUp() {
        byteMatrix1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
        byteMatrix2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
        byteMatrix3 = ByteMatrix.wrap(new byte[][] { { 9, 10 }, { 11, 12 } });

        intMatrix1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
        intMatrix2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
        intMatrix3 = IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } });

        longMatrix1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
        longMatrix2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
        longMatrix3 = LongMatrix.wrap(new long[][] { { 9L, 10L }, { 11L, 12L } });

        doubleMatrix1 = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
        doubleMatrix2 = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });
        doubleMatrix3 = DoubleMatrix.wrap(new double[][] { { 9.0, 10.0 }, { 11.0, 12.0 } });

        stringMatrix1 = Matrix.wrap(new String[][] { { "a", "b" }, { "c", "d" } });
        stringMatrix2 = Matrix.wrap(new String[][] { { "e", "f" }, { "g", "h" } });
        stringMatrix3 = Matrix.wrap(new String[][] { { "i", "j" }, { "k", "l" } });
    }

    private static long invokeSaturatedMultiply(final long left, final long right) throws Exception {
        final Method method = Matrices.class.getDeclaredMethod("saturatedMultiply", long.class, long.class);
        method.setAccessible(true);
        return (long) method.invoke(null, left, right);
    }

    private static URL codeSourceLocation(final Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
        assertEquals(rows, matrix.rowCount());
        assertEquals(columns, matrix.columnCount());
    }

    private static <T> Collection<T> rejectSnapshot(final T matrix) {
        return new AbstractCollection<>() {
            @Override
            public Iterator<T> iterator() {
                return List.of(matrix).iterator();
            }

            @Override
            public int size() {
                return 1;
            }

            @Override
            public <A> A[] toArray(final A[] destination) {
                throw new AssertionError("Result type must be validated before allocating the matrix snapshot");
            }
        };
    }

    private static <T> List<T> withoutSnapshot(final T item) {
        return new AbstractList<>() {
            @Override
            public T get(final int index) {
                return item;
            }

            @Override
            public int size() {
                return 1;
            }

            @Override
            public <A> A[] toArray(final A[] array) {
                return fail("Invalid result types must be rejected before allocating the collection snapshot");
            }
        };
    }

    private static <T> T underParallelMode(final ParallelMode mode, final Supplier<T> supplier) {
        final List<T> holder = new ArrayList<>(1);
        Matrices.runWithParallelMode(mode, () -> holder.add(supplier.get()));
        return holder.get(0);
    }

    private static com.sun.management.ThreadMXBean allocationBeanOrNull() {
        final java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();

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

    /** Bytes allocated by every live thread while {@code action} runs, including threads started meanwhile. */
    private static long allocatedByAllThreads(final com.sun.management.ThreadMXBean threads, final Runnable action) {
        final long[] idsBefore = threads.getAllThreadIds();
        final long[] bytesBefore = threads.getThreadAllocatedBytes(idsBefore);
        action.run();
        final long[] idsAfter = threads.getAllThreadIds();
        final long[] bytesAfter = threads.getThreadAllocatedBytes(idsAfter);
        final Map<Long, Long> before = new HashMap<>();

        for (int i = 0; i < idsBefore.length; i++) {
            before.put(idsBefore[i], bytesBefore[i]);
        }

        long total = 0;

        for (int i = 0; i < idsAfter.length; i++) {
            if (bytesAfter[i] >= 0) {
                final long start = before.getOrDefault(idsAfter[i], 0L);
                total += bytesAfter[i] - Math.max(0, start);
            }
        }

        return total;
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

    // Loaded in an isolated URLClassLoader by ShouldRunInParallelTests to verify sequential fallback when
    // optional parallel stream classes are absent. Must not reference enclosing MatricesTest members.
    public static class FallbackProbe {
        public static List<?> run() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final List<Integer> multiply = new ArrayList<>();
            final List<Integer> blocks = new ArrayList<>();
            final List<Integer> exact = new ArrayList<>();
            final Thread caller = Thread.currentThread();
            Matrices.matrixMultiplyInParallel(2, 3, Integer.BYTES, (r0, r1, c0, c1) -> multiply.addAll(List.of(r0, r1, c0, c1)));
            Matrices.forEachBlockInParallel(2, 4, 1, 3, Integer.BYTES, (r0, r1, c0, c1) -> blocks.addAll(List.of(r0, r1, c0, c1)));
            Matrices.matrixMultiplyExactInParallel(2, 3, Integer.BYTES, width -> null, (scratch, r0, r1, c0, c1) -> {
                if (Thread.currentThread() != caller) {
                    throw new AssertionError("fallback ran on a worker thread");
                }
                for (int row = r0; row < r1; row++) {
                    for (int column = c0; column < c1; column++) {
                        exact.add(row * 3 + column);
                    }
                }
            });
            final boolean outer = Matrices.shouldRunOuterProductInParallel(ByteMatrix.wrap(new byte[] { 1 }), 10000, i -> {
                throw new AssertionError("The sequential fallback must skip sampling");
            });
            return List.of(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(IntMatrix.empty()), outer, multiply, blocks, exact);
        }
    }

    // Public nested marker interfaces loaded across separate URLClassLoaders to test same-name interface ties.
    public interface Marker {
    }

    public interface X1 extends Marker {
    }

    public interface X2 extends Marker {
    }

    public interface Y1 extends Marker {
    }

    public interface Y2 extends Marker {
    }

    public interface First extends X1, Y1 {
    }

    public interface Second extends Y2, X2 {
    }

    // Loaded in an isolated URLClassLoader that withholds OptionalType to simulate missing optional dependencies.
    public static final class OptionalTypeFixtures {
        public static class OptionalType {
        }

        public static class Parent {
            public OptionalType optionalValue() {
                return null;
            }
        }

        public static class Left extends Parent {
        }

        public static class Right extends Parent {
        }

        public static class Third extends Parent {
        }

        public interface First {
        }

        public interface Second {
            OptionalType optionalValue();
        }

        public abstract static class FirstThenSecond implements First, Second {
        }

        public abstract static class SecondThenFirst implements Second, First {
        }
    }

    private interface ABase {
        // Marker interface for common-type tie-break regression coverage.
    }

    private interface BOther {
        // Marker interface for common-type tie-break regression coverage.
    }

    private interface ZNarrow extends ABase {
        // More-specific candidate that must eliminate ABase before lexical comparison.
    }

    private static final class TieBreakFirst implements ZNarrow, ABase, BOther {
        // Interface declaration order is intentionally different from TieBreakSecond.
    }

    private static final class TieBreakSecond implements BOther, ZNarrow, ABase {
        // Interface declaration order is intentionally different from TieBreakFirst.
    }

    private abstract static class UnaryOperatorFirst implements java.util.function.IntUnaryOperator, java.util.function.IntBinaryOperator {
    }

    private abstract static class BinaryOperatorFirst implements java.util.function.IntBinaryOperator, java.util.function.IntUnaryOperator {
    }

    private interface FoldMarker {
    }

    private static class FoldParent {
    }

    private static class FoldChildFirst extends FoldParent implements FoldMarker {
    }

    private static class FoldChildSecond extends FoldParent implements FoldMarker {
    }

    private static class FoldChildThird extends FoldParent implements FoldMarker {
    }

    private interface FoldBase {
        int value();
    }

    private interface FoldSub extends FoldBase {
    }

    private abstract static class FoldLeft implements FoldMarker, FoldBase, FoldSub {
    }

    private abstract static class FoldRight implements FoldSub, FoldBase, FoldMarker {
    }

    private interface DirectCommon {
    }

    // Sorts before DirectCommon, so the name tie-break cannot hide an input left out of the intersection.
    private interface DirectAlpha {
    }

    private interface DirectLeft extends DirectAlpha, DirectCommon {
    }

    private interface DirectMiddle extends DirectCommon, DirectAlpha {
    }

    private interface DirectRight extends DirectCommon {
    }

    private interface DirectIndirect extends DirectRight {
    }

    private interface HierarchyMarker {
    }

    private static class HierarchyBase implements HierarchyMarker {
    }

    private static class HierarchyMiddle extends HierarchyBase {
    }

    private static class HierarchyLower extends HierarchyMiddle {
    }

    private static final class HierarchyLeaf extends HierarchyLower implements HierarchyMarker {
    }

    private interface NearForA {
        void near();
    }

    private interface NearForB {
        void other();
    }

    private static class TypeA1 implements NearForB {
        @Override
        public void other() {
        }
    }

    private static class TypeA2 extends TypeA1 {
    }

    /** NearForA at distance 1, NearForB at distance 3 (via TypeA2, TypeA1). */
    private static class TypeA extends TypeA2 implements NearForA {
        @Override
        public void near() {
        }
    }

    private static class TypeB2 implements NearForA {
        @Override
        public void near() {
        }
    }

    private static class TypeB1 extends TypeB2 implements NearForB {
        @Override
        public void other() {
        }
    }

    /** NearForA at distance 3 (via TypeB1, TypeB2), NearForB at distance 2 (via TypeB1). */
    private static class TypeB extends TypeB1 {
    }

    @Nested
    class GetParallelModeTests {

        @Test
        public void defaultsToForceOffOnFreshThreadAndReflectsUpdates() throws InterruptedException {
            // Assert the library default on a fresh thread untouched by test setup.
            final AtomicReference<ParallelMode> freshThreadDefault = new AtomicReference<>();
            final Thread fresh = new Thread(() -> freshThreadDefault.set(Matrices.getParallelMode()));
            fresh.start();
            fresh.join();
            assertEquals(ParallelMode.FORCE_OFF, freshThreadDefault.get());

            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
        }
    }

    @Nested
    class SetParallelModeTests {

        @Test
        public void updatesThreadLocalModeAndRejectsNull() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());

            assertThrows(IllegalArgumentException.class, () -> Matrices.setParallelMode(null));
        }
    }

    @Nested
    class ShouldRunInParallelTests {

        @Test
        public void evaluatesMatrixElementCountUnderEachParallelMode() {
            final IntMatrix largeMatrix = IntMatrix.wrap(new int[100][100]); // 10000 elements
            final IntMatrix smallMatrix = IntMatrix.wrap(new int[10][10]); // 100 elements

            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(largeMatrix));
            assertFalse(Matrices.shouldRunInParallel(smallMatrix));

            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(largeMatrix));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(smallMatrix));

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertFalse(Matrices.shouldRunInParallel(largeMatrix));
            assertFalse(Matrices.shouldRunInParallel(smallMatrix));

            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunInParallel((IntMatrix) null));
        }

        @Test
        public void evaluatesExplicitWorkCountAroundThresholdUnderEachParallelMode() {
            final IntMatrix matrix = IntMatrix.wrap(new int[1][1]);

            Matrices.setParallelMode(ParallelMode.AUTO);
            assertFalse(Matrices.shouldRunInParallel(matrix, 100));
            assertFalse(Matrices.shouldRunInParallel(matrix, 5000));
            assertFalse(Matrices.shouldRunInParallel(matrix, 8191));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 8192));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 10000));
            assertFalse(Matrices.shouldRunInParallel(8191L));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(8192L));

            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 1));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 10000));

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertFalse(Matrices.shouldRunInParallel(matrix, 1));
            assertFalse(Matrices.shouldRunInParallel(matrix, 1_000_000));

            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunInParallel((IntMatrix) null, 100L));
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        public void rejectsNegativeWorkCountUnderEveryParallelMode(final ParallelMode mode) {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1 } });
            Matrices.setParallelMode(mode);
            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunInParallel(matrix, -1));
            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunInParallel(-1L));
        }

        @ParameterizedTest
        @CsvSource({ "false, false", "true, true" })
        public void failedSupportProbeKeepsTraversalSequential(final boolean linkageFailure, final boolean debugLogging) throws Exception {
            final var log = java.util.logging.Logger.getLogger(Matrices.class.getName());
            final var previousLevel = log.getLevel();
            final boolean previousParentHandlers = log.getUseParentHandlers();
            final var records = new ArrayList<java.util.logging.LogRecord>();
            final var handler = new java.util.logging.Handler() {
                @Override
                public void publish(final java.util.logging.LogRecord record) {
                    records.add(record);
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            log.setLevel(debugLogging ? java.util.logging.Level.FINE : java.util.logging.Level.OFF);
            log.setUseParentHandlers(false);
            log.addHandler(handler);
            // Reload the matrix and common libraries without access to the normal application loader.
            // Hiding the optional stream implementations exercises real class-initialization fallback.
            final URL[] classPath = { codeSourceLocation(Matrices.class), codeSourceLocation(N.class) };
            try (var loader = new URLClassLoader(classPath, ClassLoader.getPlatformClassLoader()) {
                boolean parallelClassesAvailable;

                @Override
                protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                    if (!parallelClassesAvailable && (name.equals("com.landawn.abacus.util.stream.ParallelArrayIntStream")
                            || name.equals("com.landawn.abacus.util.stream.ParallelIteratorIntStream"))) {
                        if (linkageFailure) {
                            throw new NoClassDefFoundError(name);
                        }
                        throw new ClassNotFoundException(name);
                    }
                    return super.loadClass(name, resolve);
                }
            }) {
                final var matrices = Class.forName(Matrices.class.getName(), true, loader);
                final var base = loader.loadClass(AbstractMatrix.class.getName());
                final var integers = loader.loadClass(IntMatrix.class.getName());
                final var mode = loader.loadClass(ParallelMode.class.getName());
                matrices.getMethod("setParallelMode", mode).invoke(null, mode.getField("FORCE_ON").get(null));
                final Object left = integers.getMethod("wrap", int[][].class).invoke(null, (Object) new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
                final Object right = integers.getMethod("wrap", int[][].class).invoke(null, (Object) new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
                assertEquals(false, matrices.getMethod("shouldRunInParallel", base, long.class).invoke(null, left, Long.MAX_VALUE));
                final Thread callingThread = Thread.currentThread();
                final var biConsumer = loader.loadClass("com.landawn.abacus.util.Throwables$IntBiConsumer");
                final var visits = new ArrayList<String>();
                final Object action = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { biConsumer }, (proxy, method, arguments) -> {
                    assertSame(callingThread, Thread.currentThread());
                    visits.add(arguments[0] + "," + arguments[1]);
                    return null;
                });
                matrices.getMethod("forEachIndices", int.class, int.class, biConsumer, boolean.class).invoke(null, 2, 3, action, true);
                assertEquals(List.of("0,0", "0,1", "0,2", "1,0", "1,1", "1,2"), visits);
                final var triConsumer = loader.loadClass("com.landawn.abacus.util.Throwables$IntTriConsumer");
                final var triples = new HashSet<String>();
                final Object cartesianAction = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { triConsumer }, (proxy, method, arguments) -> {
                    assertSame(callingThread, Thread.currentThread());
                    assertTrue(triples.add(arguments[0] + "," + arguments[1] + "," + arguments[2]));
                    return null;
                });
                matrices.getMethod("forEachCartesianIndices", base, base, triConsumer, boolean.class).invoke(null, left, right, cartesianAction, true);
                assertEquals(Set.of("0,0,0", "0,0,1", "0,0,2", "0,1,0", "0,1,1", "0,1,2", "1,0,0", "1,0,1", "1,0,2", "1,1,0", "1,1,1", "1,1,2"), triples);
                // Stream construction resolves parallel implementation classes even for sequential streams.
                // Once these classes become available, the cached failed probe must still select sequential execution.
                loader.parallelClassesAvailable = true;
                assertEquals(false, matrices.getMethod("shouldRunInParallel", base, long.class).invoke(null, left, Long.MAX_VALUE));
                final var biFunction = loader.loadClass("com.landawn.abacus.util.Throwables$IntBiFunction");
                final var binaryOperator = loader.loadClass("com.landawn.abacus.util.Throwables$IntBinaryOperator");
                final java.lang.reflect.InvocationHandler mapper = (proxy, method, arguments) -> {
                    assertSame(callingThread, Thread.currentThread());
                    return (Integer) arguments[0] * 10 + (Integer) arguments[1];
                };
                final Object objectMapper = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { biFunction }, mapper);
                final Object intMapper = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { binaryOperator }, mapper);
                final var streamType = loader.loadClass("com.landawn.abacus.util.stream.Stream");
                final var intStreamType = loader.loadClass("com.landawn.abacus.util.stream.IntStream");
                try (var stream = (AutoCloseable) matrices.getMethod("mapIndices", int.class, int.class, biFunction, boolean.class)
                        .invoke(null, 2, 3, objectMapper, true);
                     var ints = (AutoCloseable) matrices.getMethod("mapIndicesToInt", int.class, int.class, binaryOperator, boolean.class)
                             .invoke(null, 2, 3, intMapper, true)) {
                    assertEquals(false, streamType.getMethod("isParallel").invoke(stream));
                    assertEquals(false, intStreamType.getMethod("isParallel").invoke(ints));
                    assertEquals(List.of(0, 1, 2, 10, 11, 12), streamType.getMethod("toList").invoke(stream));
                    assertArrayEquals(new int[] { 0, 1, 2, 10, 11, 12 }, (int[]) intStreamType.getMethod("toArray").invoke(ints));
                }
                // Count only the probe-failure record: since abacus-common 8.3.5, the first logger created in a fresh class loader
                // (here Matrices') also receives an INFO "Initialized with JDK Logger" record, which the FINE level lets through.
                final var probeRecords = records.stream()
                        .filter(r -> r.getMessage() != null && r.getMessage().contains("fall back to sequential execution"))
                        .toList();
                assertEquals(debugLogging ? 1 : 0, probeRecords.size(), () -> "records: " + records.stream().map(r -> r.getMessage()).toList());
                if (debugLogging) {
                    assertInstanceOf(LinkageError.class, probeRecords.get(0).getThrown());
                }
            } finally {
                log.removeHandler(handler);
                log.setLevel(previousLevel);
                log.setUseParentHandlers(previousParentHandlers);
            }
        }

        @Test
        public void missingParallelStreamImplementationFallsBackToSequentialBlocks() throws Exception {
            final URL[] locations = { codeSourceLocation(Matrices.class), codeSourceLocation(FallbackProbe.class), codeSourceLocation(N.class),
                    codeSourceLocation(Sheet.class) };

            // Load both Matrices and the dependency in isolation so parallel availability is detected afresh.
            try (var loader = new URLClassLoader(locations, ClassLoader.getPlatformClassLoader()) {
                @Override
                protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                    if ("com.landawn.abacus.util.stream.ParallelIteratorIntStream".equals(name)) {
                        throw new ClassNotFoundException(name);
                    }
                    return super.loadClass(name, resolve);
                }
            }) {
                final var probe = loader.loadClass(FallbackProbe.class.getName()).getDeclaredMethod("run");
                probe.setAccessible(true);
                assertEquals(List.of(false, false, false, List.of(0, 2, 0, 3), List.of(2, 4, 1, 3), List.of(0, 1, 2, 3, 4, 5)), probe.invoke(null));
            }
        }

        @Test
        public void shouldRunInParallelLongThresholdAndNegativeRejection() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunInParallel(-1L));

            assertFalse(underParallelMode(ParallelMode.FORCE_OFF, () -> Matrices.shouldRunInParallel(10_000_000L)));
            assertFalse(underParallelMode(ParallelMode.AUTO, () -> Matrices.shouldRunInParallel(0L)));
            assertFalse(underParallelMode(ParallelMode.AUTO, () -> Matrices.shouldRunInParallel(10L)));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, underParallelMode(ParallelMode.AUTO, () -> Matrices.shouldRunInParallel(10_000_000L)));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, underParallelMode(ParallelMode.FORCE_ON, () -> Matrices.shouldRunInParallel(0L)));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, underParallelMode(ParallelMode.FORCE_ON, () -> Matrices.shouldRunInParallel(1L)));
        }
    }

    @Nested
    class SaturatedMultiplyTests {

        @ParameterizedTest
        @CsvSource({ "4, 5, 20", "1000, 1000, 1000000", "9223372036854775807, 1, 9223372036854775807", "-9223372036854775808, 1, -9223372036854775808",
                "1, 42, 42", "1, -42, -42", "0, 100, 0", "100, 0, 0", "0, 0, 0", "2147483647, 2, 4294967294", "-4, 5, -20", "4, -5, -20", "-4, -5, 20",
                "-1, 2, -2", "2, -1, -2", "9223372036854775807, 2, 9223372036854775807", "2, 9223372036854775807, 9223372036854775807",
                "9223372036854775807, 9223372036854775807, 9223372036854775807", "9223372036854775807, -2, -9223372036854775808",
                "-2, 9223372036854775807, -9223372036854775808", "-9223372036854775808, 2, -9223372036854775808",
                "-9223372036854775808, -2, 9223372036854775807", "-9223372036854775808, -9223372036854775808, 9223372036854775807" })
        public void computesExactOrClampedProduct(final long left, final long right, final long expected) throws Exception {
            assertEquals(expected, invokeSaturatedMultiply(left, right));
        }

        @Test
        public void minValueTimesNegativeOneSaturatesToMaxValueInEitherOrder() throws Exception {
            // Regression: a divide-back overflow check fails on (-1) * Long.MIN_VALUE because
            // Long.MIN_VALUE / -1 wraps to Long.MIN_VALUE in two's complement.
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(Long.MIN_VALUE, -1));
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(-1, Long.MIN_VALUE));
        }
    }

    @Nested
    class ShouldRunOuterProductInParallelTests {

        @Test
        public void autoOuterProductSkipsSamplingWhenEvenDenseInputsCannotReachTheThreshold() {
            final ByteMatrix empty = ByteMatrix.empty().resize(0, 1);
            final ByteMatrix column = ByteMatrix.wrap(new byte[][] { { 1 }, { 2 } });

            Matrices.runWithParallelMode(ParallelMode.AUTO, () -> {
                assertFalse(Matrices.shouldRunOuterProductInParallel(empty, Integer.MAX_VALUE, i -> fail()));
                assertFalse(Matrices.shouldRunOuterProductInParallel(column, 0, i -> fail()));
                final int atThreshold = Matrices.MIN_COUNT_FOR_PARALLEL / 2;
                assertFalse(Matrices.shouldRunOuterProductInParallel(column, atThreshold - 1, i -> fail()));
                assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunOuterProductInParallel(column, atThreshold, i -> true));
                assertFalse(Matrices.shouldRunOuterProductInParallel(column, atThreshold, i -> i == 0));
                assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunOuterProductInParallel(column, -1, i -> true));
            });
        }
    }

    @Nested
    class ShouldRunMatrixMultiplyInParallelTests {

        @Test
        public void rejectsNegativeResultWidth() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunMatrixMultiplyInParallel(IntMatrix.empty(), -1));
        }

        @Test
        public void parallelDecisionOnLargeWorkEstimates() {
            // Repeated rows are rejected by the identity-distinct-row invariant; verify large-but-allocatable
            // estimates opt into parallel execution under AUTO and stay sequential under FORCE_OFF.
            final int dimension = 100_000;
            final int[][] rows = new int[dimension][];
            final int[] sharedRow = new int[4];
            Arrays.fill(rows, sharedRow);
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(rows));

            final IntMatrix matrix = IntMatrix.wrap(new int[4096][4]);
            assertEquals(16_384L, matrix.elementCount());

            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunMatrixMultiplyInParallel(matrix, 1_000_000_000));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunMatrixMultiplyInParallel(matrix, Integer.MAX_VALUE));

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertFalse(Matrices.shouldRunMatrixMultiplyInParallel(matrix, Integer.MAX_VALUE));
        }
    }

    @Nested
    class MatrixMultiplyInParallelTests {

        /** Runs the block split of {@link Matrices#matrixMultiplyInParallel} and returns its blocks, checking every cell is covered once. */
        private static List<int[]> productBlocksOf(final int rows, final int columns, final int elementBytes) {
            final List<int[]> blocks = Collections.synchronizedList(new ArrayList<>());
            final AtomicIntegerArray visits = new AtomicIntegerArray(rows * columns);

            Matrices.matrixMultiplyInParallel(rows, columns, elementBytes, (fromRow, toRow, fromColumn, toColumn) -> {
                blocks.add(new int[] { fromRow, toRow, fromColumn, toColumn });

                for (int i = fromRow; i < toRow; i++) {
                    for (int j = fromColumn; j < toColumn; j++) {
                        visits.incrementAndGet(i * columns + j);
                    }
                }
            });

            for (int cell = 0; cell < rows * columns; cell++) {
                assertEquals(1, visits.get(cell), rows + "x" + columns + " cell " + cell);
            }

            return blocks;
        }

        @Test
        public void tallProductsRunAsAboutTheTargetNumberOfRowGroupsRatherThanOneTaskPerRow() {
            final int target = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;

            if (!Matrices.IS_PARALLEL_STREAM_SUPPORTED) {
                for (final int[] shape : new int[][] { { target, 2 }, { 20_000, 2 }, { target - 1, 1000 } }) {
                    final List<int[]> blocks = productBlocksOf(shape[0], shape[1], Double.BYTES);
                    assertEquals(1, blocks.size(), shape[0] + " x " + shape[1]);
                    assertArrayEquals(new int[] { 0, shape[0], 0, shape[1] }, blocks.get(0), shape[0] + " x " + shape[1]);
                }

                return;
            }

            for (final int rows : new int[] { target, target + 1, 3 * target + 5, 20_000 }) {
                final List<int[]> blocks = productBlocksOf(rows, 2, Double.BYTES);
                assertEquals(target, blocks.size(), rows + " rows");
                int fewest = Integer.MAX_VALUE;
                int most = 0;

                for (final int[] block : blocks) {
                    assertEquals(0, block[2]);
                    assertEquals(2, block[3]);
                    fewest = Math.min(fewest, block[1] - block[0]);
                    most = Math.max(most, block[1] - block[0]);
                }

                assertTrue(most - fewest <= 1, rows + " rows: groups of " + fewest + " to " + most + " rows");
            }

            // Fewer rows than the target are still split into column bands, one row each.
            for (final int[] block : productBlocksOf(target - 1, 1000, Double.BYTES)) {
                assertEquals(1, block[1] - block[0]);
            }
        }

        @Test
        public void groupedTallProductsEqualTheSequentialProductBitForBit() {
            final Random random = new Random(31);
            final int rows = 3 * Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 7;
            final double[][] left = new double[rows][5];

            for (final double[] row : left) {
                for (int k = 0; k < row.length; k++) {
                    row[k] = (random.nextDouble() - 0.5) * Math.pow(10, random.nextInt(21) - 10);
                }
            }

            final DoubleMatrix a = DoubleMatrix.wrap(left);
            final DoubleMatrix b = DoubleMatrix.random(5, 3, random);
            final IntMatrix ia = IntMatrix.random(rows, 4, random);
            final IntMatrix ib = IntMatrix.random(4, 2, random);

            final DoubleMatrix sequential = a.matrixMultiply(b);
            final IntMatrix intSequential = ia.matrixMultiply(ib);
            final DoubleMatrix[] parallel = new DoubleMatrix[1];
            final IntMatrix[] intParallel = new IntMatrix[1];
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                parallel[0] = a.matrixMultiply(b);
                intParallel[0] = ia.matrixMultiply(ib);
            });

            assertEquals(sequential, parallel[0]);
            assertEquals(intSequential, intParallel[0]);
        }

        @Test
        public void productSplitsRoundTheMinimumBandWidthUpToWholeElements() {
            // A 42-element band of 3-byte cells is two bytes short of the minimum.
            final int columns = 2 * (Matrices.MATRIX_MULTIPLY_MIN_BAND_BYTES / 3);
            final AtomicInteger ordinary = new AtomicInteger();
            final AtomicInteger exact = new AtomicInteger();
            Matrices.matrixMultiplyInParallel(1, columns, 3, (r0, r1, c0, c1) -> {
                assertEquals(columns, c1 - c0);
                ordinary.incrementAndGet();
            });
            Matrices.matrixMultiplyExactInParallel(1, columns, 3, width -> width, (width, r0, r1, c0, c1) -> {
                assertEquals(columns, c1 - c0);
                assertEquals(columns, width);
                exact.incrementAndGet();
            });
            assertEquals(1, ordinary.get());
            assertEquals(1, exact.get());
        }
    }

    @Nested
    class ExactBandSchedulerTests {

        @Test
        public void singleWindowCoversEveryBandAndReusesNullScratch() {
            final int[][] visits = new int[4][128];
            final AtomicInteger allocations = new AtomicInteger();
            final var scheduler = new Matrices.ExactBandScheduler<>(4, 128, Integer.BYTES, 4, width -> {
                allocations.incrementAndGet();
                return null;
            }, (scratch, r0, r1, c0, c1) -> {
                for (int i = r0; i < r1; i++) {
                    for (int j = c0; j < c1; j++) {
                        visits[i][j]++;
                    }
                }
            });
            scheduler.work();
            scheduler.work();
            assertEquals(1, allocations.get());
            for (final int[] row : visits) {
                for (final int visitsToCell : row) {
                    assertEquals(1, visitsToCell);
                }
            }
        }

        @Test
        public void anInterruptedWorkerKeepsItsClaimAndRestoresItsInterrupt() throws InterruptedException {
            checkWindow(null, false);
        }

        @Test
        public void aFailedBandWakesWorkersEvenThoughItsRowCanNeverFinish() throws InterruptedException {
            checkWindow(new ArithmeticException("overflow"), false);
        }

        @Test
        public void anUndeclaredScratchFailureAlsoWakesWaitingWorkers() throws InterruptedException {
            checkWindow(new IOException("scratch failure"), true);
        }

        // Simulate a callback from a language that does not enforce Java's checked exceptions.
        @SuppressWarnings("unchecked")
        private static <E extends Throwable> void raise(final Throwable failure) throws E {
            throw (E) failure;
        }

        private static void checkWindow(final Throwable failure, final boolean failInScratch) throws InterruptedException {
            // Only one row fits. Hold its first band until the second worker has claimed a band of the next row.
            final int columns = Matrices.MATRIX_MULTIPLY_EXACT_WINDOW_CELLS;
            final CountDownLatch firstEntered = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            final AtomicIntegerArray visited = new AtomicIntegerArray(2);
            final Runnable holdFirstBand = () -> {
                firstEntered.countDown();
                try {
                    release.await();
                } catch (final InterruptedException e) {
                    throw new AssertionError(e);
                }
                if (failure != null) {
                    raise(failure);
                }
            };
            final var scheduler = new Matrices.ExactBandScheduler<>(2, columns, Integer.BYTES, 2, width -> {
                // The second worker starts only after the first has entered the callback.
                if (failInScratch && firstEntered.getCount() != 0) {
                    holdFirstBand.run();
                }
                return null;
            }, (scratch, r0, r1, c0, c1) -> {
                if (r0 == 0 && c0 == 0) {
                    holdFirstBand.run();
                }
                visited.addAndGet(r0, c1 - c0);
            });

            final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
            final AtomicReference<Throwable> secondFailure = new AtomicReference<>();
            final AtomicBoolean interrupted = new AtomicBoolean();
            final Thread first = Thread.ofPlatform().daemon(true).uncaughtExceptionHandler((t, e) -> firstFailure.set(e)).start(scheduler::work);
            final Thread second = Thread.ofPlatform().daemon(true).uncaughtExceptionHandler((t, e) -> secondFailure.set(e)).unstarted(() -> {
                scheduler.work();
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            try {
                assertTrue(firstEntered.await(5, TimeUnit.SECONDS));
                second.start();
                awaitParked(second);
                assertTrue(visited.get(0) > 0);
                assertEquals(0, visited.get(1));
                if (failure == null) {
                    second.interrupt();
                    awaitParked(second);
                }
            } finally {
                release.countDown();
                first.join(5000);
                second.join(5000);
            }

            assertFalse(first.isAlive());
            assertFalse(second.isAlive());
            assertSame(failure, firstFailure.get());
            assertNull(secondFailure.get());
            assertEquals(failure == null, interrupted.get());
            if (failure == null) {
                assertEquals(columns, visited.get(0));
            }
            assertEquals(failure == null ? columns : 0, visited.get(1));
        }

        private static void awaitParked(final Thread worker) {
            final long start = System.nanoTime();
            while (worker.isAlive() && (worker.isInterrupted() || worker.getState() != Thread.State.WAITING)
                    && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            assertEquals(Thread.State.WAITING, worker.getState());
            assertFalse(worker.isInterrupted());
        }
    }

    @Nested
    class ForEachBlockInParallelTests {

        /** Runs the block split of {@link Matrices#forEachBlockInParallel} and returns its blocks, sorted, as {fromRow, toRow, fromColumn, toColumn}. */
        private static List<int[]> blocksOf(final int fromRow, final int toRow, final int fromColumn, final int toColumn, final int elementBytes) {
            final List<int[]> blocks = Collections.synchronizedList(new ArrayList<>());
            Matrices.forEachBlockInParallel(fromRow, toRow, fromColumn, toColumn, elementBytes, (r0, r1, c0, c1) -> blocks.add(new int[] { r0, r1, c0, c1 }));
            final List<int[]> sorted = new ArrayList<>(blocks);
            sorted.sort(Comparator.<int[]> comparingInt(b -> b[0]).thenComparingInt(b -> b[2]));
            return sorted;
        }

        @Test
        public void emptyBlocksStillValidateBothRangesAndExecutionArguments() {
            final Matrices.BlockAction<RuntimeException> unexpected = (r0, r1, c0, c1) -> {
                throw new AssertionError("Empty block");
            };
            Matrices.forEachBlockInParallel(1, 1, 2, Integer.MAX_VALUE, 1, 1, unexpected);
            Matrices.forEachBlockInParallel(1, Integer.MAX_VALUE, 2, 2, 1, 1, unexpected);
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(1, 1, 3, 2, 1, 1, unexpected));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(2, 1, 3, 3, 1, 1, unexpected));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 0, 1, unexpected));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 1, 0, unexpected));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 1, 1, null));
        }

        @Test
        public void shortWideRegionSplitsIntoTwoFullHeightColumnBands() {
            final List<int[]> blocks = blocksOf(5, 8, 10, 810, Long.BYTES);

            if (Matrices.IS_PARALLEL_STREAM_SUPPORTED) {
                assertEquals(2, blocks.size());
                assertArrayEquals(new int[] { 5, 8, 10, 410 }, blocks.get(0));
                assertArrayEquals(new int[] { 5, 8, 410, 810 }, blocks.get(1));
            } else {
                // Without parallel streams, the whole region is one block on the calling thread.
                assertEquals(1, blocks.size());
                assertArrayEquals(new int[] { 5, 8, 10, 810 }, blocks.get(0));
            }

            // And forEachIndices visits every position of that region exactly once.
            final AtomicIntegerArray visits = new AtomicIntegerArray(3 * 800);
            Matrices.forEachIndices(5, 8, 10, 810, (i, j) -> visits.incrementAndGet((i - 5) * 800 + j - 10), true);

            for (int cell = 0; cell < visits.length(); cell++) {
                assertEquals(1, visits.get(cell), "cell " + cell);
            }
        }

        @Test
        public void coversSubregionsExactlyOncePropagatesCheckedExceptionsAndValidatesMultiplyArgs() throws Exception {
            for (final int elementBytes : new int[] { 1, 2, 4, 8 }) {
                final int minBandWidth = Matrices.MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes;
                final int fromRow = 3;
                final int toRow = 7;
                final int fromCol = 5;
                final int toCol = 310;
                final int rows = toRow - fromRow;
                final int cols = toCol - fromCol;
                final AtomicIntegerArray visits = new AtomicIntegerArray(rows * cols);

                Matrices.forEachBlockInParallel(fromRow, toRow, fromCol, toCol, elementBytes, (r0, r1, c0, c1) -> {
                    assertTrue(r0 >= fromRow && r1 <= toRow && r0 < r1);
                    assertTrue(c0 >= fromCol && c1 <= toCol && c0 < c1);
                    assertTrue((c1 - c0) >= Math.min(minBandWidth, cols));

                    for (int i = r0; i < r1; i++) {
                        for (int j = c0; j < c1; j++) {
                            visits.incrementAndGet((i - fromRow) * cols + (j - fromCol));
                        }
                    }
                });

                for (int idx = 0; idx < rows * cols; idx++) {
                    assertEquals(1, visits.get(idx), "elementBytes=" + elementBytes + " idx=" + idx);
                }
            }

            final IOException failure = new IOException("boom");
            assertSame(failure, assertThrows(IOException.class, () -> Matrices.forEachBlockInParallel(0, 4, 0, 200, Integer.BYTES, (r0, r1, c0, c1) -> {
                if (r0 <= 2 && 2 < r1) {
                    throw failure;
                }
            })));

            assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyInParallel(-1, 1, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyInParallel(1, -1, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyInParallel(1, 1, 0, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyInParallel(1, 1, 4, null));
        }

        @Test
        public void keepsEveryBlockAboveMinimumWorkOnAnyCoreCount() throws Exception {
            // Without parallel streams, every region is one block on the calling thread: there is no split to check.
            assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");

            final int target = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;
            final int minWork = Matrices.MIN_PARALLEL_BLOCK_WORK;

            // { rows, cols, elementBytes, cellCost, exact task count, or -1 where it depends on the core count }
            final int[][] cases = { { 100_000, 3, 8, 1, -1 }, // tall and narrow: full-width row groups
                    { 2_000, 2_000, 4, 1, -1 }, // square: row groups
                    { 2, 100_000, 8, 1, -1 }, // few wide rows: column bands (the 64-core 1,020-cell case)
                    { 2, 20_000, 8, 1, 38 }, // 39 tasks wanted; 19 bands per row keep each band >= 1,024 cells
                    { 5, 1_000, 8, 1, 2 }, // 4 tasks wanted, but one-row groups would be 1,000 cells: two groups
                    { 4, 200, 4, 1, 2 }, // small: the two-task floor (two row groups)
                    { 1, 300, 1, 1, 2 }, // one row: two 150-byte bands (>= the 128-byte floor)
                    { 1, 100, 1, 1, 1 }, // one row narrower than two 128-byte bands: a single block
                    { 1, 1, 8, 1, 1 }, // a single cell runs on the calling thread
                    { 1, 64, 1, 128, 8 }, // a 128-matrix byte fold: 8,192 work in 8 bands of 8 cells
                    { 16, 64, 1, 128, -1 }, // a taller fold: bands sized by work, not by output cells
                    { 3, 7, 8, Integer.MAX_VALUE, 21 }, // a huge per-cell cost: one-cell bands, no int overflow in the sizing
                    { 3, 800, 8, 1, 2 }, // row groups would be 800 + 1600: two full-height 3 x 400 bands instead
                    { 3, 683, 8, 1, 2 }, // no two rectangles reach 1,024: the floor's most even cut is 3 x 341 + 3 x 342
                    { 7, 300, 8, 1, 2 }, // 2,100 work: two 3- and 4-row groups would be 900 + 1200; two 7 x 150 bands reach it
                    { 1, 84, 1, 3, 2 } }; // cost 3: bands may be 128 / 1 / 3 = 42 columns (rounded down), so two 42-byte bands

            for (final int[] c : cases) {
                final int rows = c[0];
                final int cols = c[1];
                final int elementBytes = c[2];
                final int cellCost = c[3];
                final String label = rows + "x" + cols + " cost " + cellCost;
                final long work = (long) rows * cols * cellCost;
                final int desired = (int) Math.min(target, Math.max(2, work / minWork));
                final int minBandWidth = Math.max(1, Matrices.MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes / cellCost);
                final int minTaskCells = (minWork - 1) / cellCost + 1;
                final boolean rowCutQualifies = rows >= 2 * ((minTaskCells - 1) / cols + 1);
                final boolean columnCutQualifies = cols >= 2 * Math.max(minBandWidth, (minTaskCells - 1) / rows + 1);
                final boolean minimumReachable = rowCutQualifies || columnCutQualifies;
                final AtomicIntegerArray visits = new AtomicIntegerArray(rows * cols);
                final AtomicInteger blocks = new AtomicInteger();
                final AtomicLong smallestBlock = new AtomicLong(Long.MAX_VALUE);
                final Thread caller = Thread.currentThread();
                final AtomicInteger onCaller = new AtomicInteger();

                Matrices.forEachBlockInParallel(0, rows, 0, cols, elementBytes, cellCost, (r0, r1, c0, c1) -> {
                    blocks.incrementAndGet();

                    if (Thread.currentThread() == caller) {
                        onCaller.incrementAndGet();
                    }

                    final long cells = (long) (r1 - r0) * (c1 - c0);
                    smallestBlock.accumulateAndGet(cells, Math::min);

                    if (minimumReachable) {
                        assertTrue(cells * cellCost >= minWork, label + " block too small: " + cells + " cells");
                    }

                    if (c1 - c0 != cols) {
                        assertTrue(r1 - r0 == 1 || r1 - r0 == rows, label + " a banded block must be one row or the full height");
                        assertTrue(c1 - c0 >= minBandWidth, label + " band narrower than the cache-line minimum: " + (c1 - c0));
                    }

                    for (int i = r0; i < r1; i++) {
                        for (int j = c0; j < c1; j++) {
                            visits.incrementAndGet(i * cols + j);
                        }
                    }
                });

                for (int idx = 0; idx < rows * cols; idx++) {
                    assertEquals(1, visits.get(idx), label + " idx=" + idx);
                }

                assertTrue(blocks.get() <= target, label + " more tasks than the target: " + blocks.get());

                if (work >= 2L * minWork) {
                    final long minTasks = Math.max(2, Math.min(desired / 2, (long) rows * (cols / minBandWidth)));
                    assertTrue(blocks.get() >= minTasks, label + " too few tasks: " + blocks.get() + " of " + desired);
                } else {
                    assertTrue(blocks.get() <= 2, label + " the two-task floor must not split further: " + blocks.get());
                }

                if (!minimumReachable && blocks.get() == 2) {
                    final long rowHalf = (long) (rows / 2) * cols;
                    final long columnHalf = cols / 2 >= minBandWidth ? (long) rows * (cols / 2) : -1;
                    assertEquals(Math.max(rowHalf, columnHalf), smallestBlock.get(), label + " the floor's cut is not the most even");
                }

                if (c[4] >= 0) {
                    assertEquals(c[4], blocks.get(), label + " task count");
                }

                if (blocks.get() == 1) {
                    assertEquals(1, onCaller.get(), label + " single block runs on the calling thread");
                }
            }

            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 2, 0, 2, 4, 0, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(2, 2, 4, -1, (r0, r1, c0, c1) -> {
            }));

            // Element-wise results stay identical to sequential on the coarsened split, including a range that does not start at 0.
            final LongMatrix tall = LongMatrix.random(100_000, 3, new Random(7));
            assertEquals(underParallelMode(ParallelMode.FORCE_OFF, () -> tall.map(v -> v ^ 0x5a)),
                    underParallelMode(ParallelMode.FORCE_ON, () -> tall.map(v -> v ^ 0x5a)));
            assertEquals(underParallelMode(ParallelMode.FORCE_OFF, () -> tall.add(tall)), underParallelMode(ParallelMode.FORCE_ON, () -> tall.add(tall)));
            final AtomicInteger regionVisits = new AtomicInteger();
            underParallelMode(ParallelMode.FORCE_ON, () -> {
                tall.forEach(10, 99_990, 1, 3, v -> regionVisits.incrementAndGet());
                return null;
            });
            assertEquals((99_990 - 10) * 2, regionVisits.get());
        }

        @Test
        public void validatesShapeRangeElementBytesAndAction() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(-1, 2, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(2, -1, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(-1, 2, 0, 2, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(3, 2, 0, 2, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(0, 2, -1, 2, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(0, 2, 3, 2, 4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 2, 0, 2, 0, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 2, 0, 2, -4, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 0, (r0, r1, c0, c1) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 4, null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 2, 0, 2, 4, null));
        }

        @Test
        public void forEachCallbackBlockValidatesRangeBeforeElementBytesAndNarrowRowBatchingCoversEveryCell() {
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
    }

    @Nested
    class IsSameShapeTests {

        @Test
        public void twoMatricesMatchOrDifferByRowsOrColumns() {
            assertTrue(Matrices.isSameShape(intMatrix1, intMatrix2));
            assertTrue(Matrices.isSameShape(byteMatrix1, byteMatrix2));
            assertTrue(Matrices.isSameShape(IntMatrix.empty(), IntMatrix.empty()));
            assertTrue(Matrices.isSameShape(IntMatrix.wrap(new int[][] { { 1 } }), IntMatrix.wrap(new int[][] { { 2 } })));

            assertFalse(Matrices.isSameShape(intMatrix1, IntMatrix.wrap(new int[][] { { 1, 2 } })));
            assertFalse(Matrices.isSameShape(intMatrix1, IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } })));
            assertFalse(Matrices.isSameShape(intMatrix1, IntMatrix.wrap(new int[][] { { 1, 2, 3 } })));

            assertThrows(IllegalArgumentException.class, () -> intMatrix1.isSameShape((IntMatrix) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(null, intMatrix2));
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(intMatrix1, null));
        }

        @Test
        public void threeMatricesMatchOrRejectMismatchedAndNullInputs() {
            assertTrue(Matrices.isSameShape(intMatrix1, intMatrix2, intMatrix3));

            final IntMatrix differentShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertFalse(Matrices.isSameShape(intMatrix1, differentShape, intMatrix3));
            assertFalse(Matrices.isSameShape(intMatrix1, intMatrix2, differentShape));
            assertFalse(
                    Matrices.isSameShape(intMatrix1, IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 }, { 9, 10 } }), IntMatrix.wrap(new int[][] { { 11 } })));

            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(null, intMatrix2, intMatrix3));
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(intMatrix1, null, intMatrix3));
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(intMatrix1, intMatrix2, null));
        }

        @Test
        public void collectionHandlesNullEmptySingleMatchingMismatchedAndLeadingNull() {
            assertTrue(Matrices.isSameShape((Collection<IntMatrix>) null));
            assertTrue(Matrices.isSameShape(Collections.emptyList()));
            assertTrue(Matrices.isSameShape(List.of(intMatrix1)));
            assertTrue(Matrices.isSameShape(List.of(intMatrix1, intMatrix2, intMatrix3)));

            final IntMatrix differentShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertFalse(Matrices.isSameShape(List.of(intMatrix1, differentShape)));
            assertFalse(Matrices.isSameShape(List.of(intMatrix1, intMatrix2, differentShape)));
            assertFalse(Matrices.isSameShape(Arrays.asList(null, intMatrix1)));
        }

        @Test
        public void handlesEmptyIteratorDespiteNonEmptySize() {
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
        public void comparesCrossTypeMatricesInTwoAndThreeArgOverloads() {
            final IntMatrix ints = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final DoubleMatrix doubles = DoubleMatrix.wrap(new double[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", "e", "f" } });
            final Matrix<Integer> zeroByFour = Matrix.empty(Integer.class, 4);

            assertTrue(Matrices.isSameShape(ints, doubles));
            assertTrue(Matrices.isSameShape(ints, doubles, strings));
            assertFalse(Matrices.isSameShape(ints, doubles, zeroByFour));
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(ints, null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(ints, doubles, null));
        }
    }

    @Nested
    class NewMatrixArrayTests {

        static List<Arguments> elementTypes() {
            return List.of(Arguments.of(int.class, Integer[][].class, 3, 4), Arguments.of(long.class, Long[][].class, 4, 3),
                    Arguments.of(double.class, Double[][].class, 2, 5), Arguments.of(boolean.class, Boolean[][].class, 2, 2),
                    Arguments.of(Integer.class, Integer[][].class, 3, 4), Arguments.of(Double.class, Double[][].class, 1, 1),
                    Arguments.of(String.class, String[][].class, 2, 5));
        }

        @ParameterizedTest
        @MethodSource("elementTypes")
        public void allocatesMatrixArrayForPrimitiveAndReferenceTypes(final Class<?> elementType, final Class<?> expectedArrayClass, final int rows,
                final int cols) {
            final Object[][] arr = Matrices.newMatrixArray(rows, cols, elementType);
            assertNotNull(arr);
            assertSame(expectedArrayClass, arr.getClass());
            assertEquals(rows, arr.length);
            for (final Object[] row : arr) {
                assertEquals(cols, row.length);
                for (final Object cell : row) {
                    assertNull(cell);
                }
            }
        }

        @Test
        public void allocatesSingleVectorAndLargeDimensions() {
            final String[][] singleRow = Matrices.newMatrixArray(1, 5, String.class);
            assertEquals(1, singleRow.length);
            assertEquals(5, singleRow[0].length);

            final Double[][] singleCol = Matrices.newMatrixArray(5, 1, Double.class);
            assertEquals(5, singleCol.length);
            assertEquals(1, singleCol[0].length);

            final Integer[][] largeBoxed = Matrices.newMatrixArray(100, 100, Integer.class);
            assertEquals(100, largeBoxed.length);
            assertEquals(100, largeBoxed[99].length);

            final Integer[][] largePrimitive = Matrices.newMatrixArray(100, 100, int.class);
            assertEquals(100, largePrimitive.length);
            assertEquals(100, largePrimitive[99].length);
        }

        @Test
        public void handlesZeroRowsAndZeroColumnsIndependently() {
            final String[][] empty = Matrices.newMatrixArray(0, 0, String.class);
            assertEquals(0, empty.length);

            final String[][] zeroRows = Matrices.newMatrixArray(0, 5, String.class);
            assertEquals(0, zeroRows.length);
            assertEquals(String[].class, zeroRows.getClass().getComponentType());

            final Integer[][] zeroRowsPrimitive = Matrices.newMatrixArray(0, 5, int.class);
            assertEquals(0, zeroRowsPrimitive.length);
            assertEquals(Integer[].class, zeroRowsPrimitive.getClass().getComponentType());

            final Integer[][] zeroCols = Matrices.newMatrixArray(5, 0, int.class);
            assertEquals(5, zeroCols.length);
            assertEquals(0, zeroCols[0].length);

            final String[][] zeroColsString = Matrices.newMatrixArray(3, 0, String.class);
            assertEquals(3, zeroColsString.length);
            assertEquals(0, zeroColsString[0].length);
        }

        @Test
        public void allocatesDistinctObjectRowsOnBothSidesOfTheEightRowSwitch() {
            for (final int rows : new int[] { 0, 1, 8, 9, 20 }) {
                final Object[][] array = Matrices.newMatrixArray(rows, 3, Object.class);
                assertEquals(Object[][].class, array.getClass());
                assertEquals(rows, array.length);

                for (int i = 0; i < rows; i++) {
                    assertEquals(Object[].class, array[i].getClass());
                    assertEquals(3, array[i].length);

                    if (i > 0) {
                        assertNotSame(array[i - 1], array[i]);
                    }
                }
            }

            assertNotSame(Matrices.newMatrixArray(0, 3, Object.class), Matrices.newMatrixArray(0, 3, Object.class));
        }

        @Test
        public void voidWrapperRemainsAValidReferenceElementTypeIncludingEmptyDimensions() {
            for (final int rows : new int[] { 0, 2 }) {
                for (final int columns : new int[] { 0, 3 }) {
                    final Void[][] result = Matrices.newMatrixArray(rows, columns, Void.class);

                    assertSame(Void[][].class, result.getClass());
                    assertEquals(rows, result.length);

                    for (final Void[] row : result) {
                        assertSame(Void[].class, row.getClass());
                        assertEquals(columns, row.length);

                        for (final Void value : row) {
                            assertNull(value);
                        }
                    }

                    if (rows > 1) {
                        assertNotSame(result[0], result[1]);
                    }
                }
            }
        }

        @Test
        public void rejectsNegativeDimensionsNullTypeAndVoidClass() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(-1, 3, String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(3, -1, String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(2, 2, null));

            // void.class reports isPrimitive() but has no wrapper; verify explicit diagnostic.
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(2, 3, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(0, 0, void.class)).getMessage());

            // Validation order: shape first, then null, then void.
            assertEquals("rowCount cannot be negative: -1",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(-1, 3, void.class)).getMessage());
        }

        @Test
        public void alwaysAllocatesFreshZeroRowOuterArrayAndDistinctZeroColRows() {
            final String[][] zeroByZeroA = Matrices.newMatrixArray(0, 0, String.class);
            final String[][] zeroByZeroB = Matrices.newMatrixArray(0, 0, String.class);
            assertNotSame(zeroByZeroA, zeroByZeroB);
            assertEquals(0, zeroByZeroA.length);

            final Integer[][] zeroByHugeA = Matrices.newMatrixArray(0, Integer.MAX_VALUE, int.class);
            final Integer[][] zeroByHugeB = Matrices.newMatrixArray(0, Integer.MAX_VALUE, int.class);
            assertNotSame(zeroByHugeA, zeroByHugeB);
            assertEquals(Integer[][].class, zeroByHugeA.getClass());

            final String[][] threeByZero = Matrices.newMatrixArray(3, 0, String.class);
            assertEquals(3, threeByZero.length);
            assertNotSame(threeByZero[0], threeByZero[1]);
            assertNotSame(threeByZero[1], threeByZero[2]);
            assertNotSame(threeByZero[0], threeByZero[2]);

            final Class<?> excessiveArrayType = Array.newInstance(Object.class, new int[254]).getClass();
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(0, 0, void.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(0, 0, excessiveArrayType));
        }

        @Test
        public void allocatesIndependentTypedRowsOnBothAllocationPaths() {
            // rowCount >= columnCount allocates row by row; fewer, longer rows keep the single native call.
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
        public void rejectsOverDeepTypeBeforeAllocatingAnything() {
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
    }

    @Nested
    class RunWithParallelModeTests {

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        public void appliesModeInsideActionAndRestoresOnNormalReturnOrException(final ParallelMode initialMode) {
            Matrices.setParallelMode(initialMode);

            for (final ParallelMode targetMode : ParallelMode.values()) {
                final AtomicInteger executions = new AtomicInteger();
                Matrices.runWithParallelMode(targetMode, () -> {
                    assertEquals(targetMode, Matrices.getParallelMode());
                    executions.incrementAndGet();
                });
                assertEquals(1, executions.get());
                assertEquals(initialMode, Matrices.getParallelMode());

                assertThrows(RuntimeException.class, () -> Matrices.runWithParallelMode(targetMode, () -> {
                    assertEquals(targetMode, Matrices.getParallelMode());
                    throw new RuntimeException("test exception");
                }));
                assertEquals(initialMode, Matrices.getParallelMode());
            }
        }

        @Test
        public void rejectsNullAction() {
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, (Throwables.Runnable<RuntimeException>) null));
        }

        @Test
        public void matrixMultiplyParallelMatchesSequentialOnSkinnyShapes() {
            final IntMatrix tall = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 }, { 7, 8 }, { 9, 10 } }); // 5x2
            final IntMatrix wide = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5 }, { 6, 7, 8, 9, 10 } }); // 2x5
            final IntMatrix[] results = new IntMatrix[4];

            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> results[0] = tall.matrixMultiply(wide));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> results[1] = tall.matrixMultiply(wide));
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> results[2] = wide.matrixMultiply(tall));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> results[3] = wide.matrixMultiply(tall));

            assertArrayEquals(
                    new int[][] { { 13, 16, 19, 22, 25 }, { 27, 34, 41, 48, 55 }, { 41, 52, 63, 74, 85 }, { 55, 70, 85, 100, 115 }, { 69, 88, 107, 126, 145 } },
                    results[0].unsafeBackingArray());
            assertEquals(results[0], results[1]);
            assertEquals(results[2], results[3]);
        }

        @Test
        public void matrixMultiplyParallelMatchesSequentialBitwiseForDouble() {
            final double[][] left = new double[3][7];
            final double[][] right = new double[7][4];

            for (int i = 0; i < 3; i++) {
                for (int k = 0; k < 7; k++) {
                    left[i][k] = Math.sqrt(i + 1) / (k + 1);
                }
            }

            for (int k = 0; k < 7; k++) {
                for (int j = 0; j < 4; j++) {
                    right[k][j] = Math.cbrt(k + 1) * (j + 0.25);
                }
            }

            final DoubleMatrix a = DoubleMatrix.wrap(left);
            final DoubleMatrix b = DoubleMatrix.wrap(right);
            final DoubleMatrix[] results = new DoubleMatrix[2];

            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> results[0] = a.matrixMultiply(b));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> results[1] = a.matrixMultiply(b));

            assertEquals(results[0], results[1]);
        }

        @Test
        public void positionMutatorsVisitEveryCellOnceUnderForcedParallelism() {
            final int rowCount = 64;
            final int columnCount = 4;
            final int cellCount = rowCount * columnCount;

            final BooleanMatrix booleanMatrix = BooleanMatrix.wrap(new boolean[rowCount][columnCount]);
            final AtomicInteger booleanCalls = new AtomicInteger();
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> booleanMatrix.updateAll((i, j) -> {
                booleanCalls.incrementAndGet();
                return i == rowCount - 1;
            }));
            assertEquals(cellCount, booleanCalls.get());
            assertTrue(booleanMatrix.get(rowCount - 1, 0));
            assertFalse(booleanMatrix.get(0, 0));

            final ByteMatrix byteMatrix = ByteMatrix.wrap(new byte[rowCount][columnCount]);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> byteMatrix.updateAll((i, j) -> (byte) i));
            assertEquals((byte) (rowCount - 1), byteMatrix.get(rowCount - 1, 0));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> byteMatrix.replaceIf((i, j) -> i == 0, (byte) 42));
            assertEquals((byte) 42, byteMatrix.get(0, 0));

            final CharMatrix charMatrix = CharMatrix.wrap(new char[rowCount][columnCount]);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> charMatrix.updateAll((i, j) -> (char) i));
            assertEquals((char) (rowCount - 1), charMatrix.get(rowCount - 1, 0));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> charMatrix.replaceIf((i, j) -> i == 0, 'x'));
            assertEquals('x', charMatrix.get(0, 0));

            final ShortMatrix shortMatrix = ShortMatrix.wrap(new short[rowCount][columnCount]);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> shortMatrix.updateAll((i, j) -> (short) i));
            assertEquals((short) (rowCount - 1), shortMatrix.get(rowCount - 1, 0));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> shortMatrix.replaceIf((i, j) -> i == 0, (short) 42));
            assertEquals((short) 42, shortMatrix.get(0, 0));

            final IntMatrix intMatrix = IntMatrix.wrap(new int[rowCount][columnCount]);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> intMatrix.updateAll((i, j) -> i));
            assertEquals(rowCount - 1, intMatrix.get(rowCount - 1, 0));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> intMatrix.replaceIf((i, j) -> i == 0, 42));
            assertEquals(42, intMatrix.get(0, 0));

            final LongMatrix longMatrix = LongMatrix.wrap(new long[rowCount][columnCount]);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> longMatrix.updateAll((i, j) -> (long) i));
            assertEquals(rowCount - 1L, longMatrix.get(rowCount - 1, 0));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> longMatrix.replaceIf((i, j) -> i == 0, 42L));
            assertEquals(42L, longMatrix.get(0, 0));

            final FloatMatrix floatMatrix = FloatMatrix.wrap(new float[rowCount][columnCount]);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> floatMatrix.updateAll((i, j) -> (float) i));
            assertEquals(rowCount - 1.0f, floatMatrix.get(rowCount - 1, 0));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> floatMatrix.replaceIf((i, j) -> i == 0, 42.0f));
            assertEquals(42.0f, floatMatrix.get(0, 0));

            final DoubleMatrix doubleMatrix = DoubleMatrix.wrap(new double[rowCount][columnCount]);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> doubleMatrix.updateAll((i, j) -> (double) i));
            assertEquals(rowCount - 1.0, doubleMatrix.get(rowCount - 1, 0));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> doubleMatrix.replaceIf((i, j) -> i == 0, 42.0));
            assertEquals(42.0, doubleMatrix.get(0, 0));
        }
    }

    @Nested
    class CallWithParallelModeTests {

        @Test
        public void sameModeScopesRestoreChangesMadeByTheCallback() {
            final IllegalStateException failure = new IllegalStateException();
            for (final ParallelMode mode : ParallelMode.values()) {
                final ParallelMode other = mode == ParallelMode.FORCE_OFF ? ParallelMode.AUTO : ParallelMode.FORCE_OFF;
                Matrices.setParallelMode(mode);
                assertSame(other, Matrices.callWithParallelMode(mode, () -> {
                    Matrices.setParallelMode(other);
                    return Matrices.getParallelMode();
                }));
                assertSame(mode, Matrices.getParallelMode());

                assertSame(failure, assertThrows(IllegalStateException.class, () -> Matrices.runWithParallelMode(mode, () -> {
                    Matrices.setParallelMode(other);
                    throw failure;
                })));
                assertSame(mode, Matrices.getParallelMode());
            }
        }

        @Test
        public void returnsValuesIncludingNullPropagatesCheckedExceptionsAndRestoresPriorMode() throws Exception {
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
            final String modeResult = Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> Matrices.getParallelMode().name());
            assertEquals("FORCE_ON", modeResult);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
            assertNull(Matrices.callWithParallelMode(ParallelMode.AUTO, () -> null));
            assertThrows(IOException.class, () -> Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> {
                assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
                throw new IOException("expected");
            }));
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
        }
    }

    @Nested
    class ForEachIndicesTests {

        /** Far longer than a loaded machine takes to start a worker. Only a failing test waits this long. */
        private static final int TIMEOUT_SECONDS = 30;

        /** Records the threads that run it, and holds each callback until three have joined or one wait has timed out. */
        private static final class ThreadGate {
            private final Set<Thread> threads = ConcurrentHashMap.newKeySet();
            private final CountDownLatch joined = new CountDownLatch(3);
            private final AtomicBoolean gaveUp = new AtomicBoolean();

            double pass(final double value) {
                if (threads.add(Thread.currentThread())) {
                    joined.countDown();
                }

                if (joined.getCount() > 0 && !gaveUp.get()) {
                    try {
                        if (!joined.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                            gaveUp.set(true);
                        }
                    } catch (final InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }

                return value;
            }
        }

        /** Interrupts the caller from the first task, and keeps that task running until the waiting caller has noticed. */
        private static void interruptOnce(final Thread caller, final AtomicBoolean first) {
            if (first.compareAndSet(true, false)) {
                caller.interrupt();
                // The wait for this task clears the flag when it notices the interrupt.
                final long start = System.nanoTime();
                while (caller.isInterrupted() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)) {
                    Thread.onSpinWait();
                }
            }
        }

        // JVM callbacks written in languages without checked exceptions can throw Throwable directly.
        @SuppressWarnings("unchecked")
        private static <E extends Throwable> void throwUnchecked(final Throwable failure) throws E {
            throw (E) failure;
        }

        @Test
        public void visitsFullGridSequentiallyAndInParallel() {
            final int[][] seq = new int[2][3];
            Matrices.forEachIndices(2, 3, (i, j) -> seq[i][j] = i * 10 + j, false);
            assertArrayEquals(new int[][] { { 0, 1, 2 }, { 10, 11, 12 } }, seq);

            // Explicit inParallel=true runs independently of thread-local FORCE_OFF.
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            final int[][] par = new int[10][10];
            Matrices.forEachIndices(10, 10, (i, j) -> par[i][j] = i * 10 + j, true);
            for (int i = 0; i < 10; i++) {
                for (int j = 0; j < 10; j++) {
                    assertEquals(i * 10 + j, par[i][j]);
                }
            }

            final List<String> single = new ArrayList<>();
            Matrices.forEachIndices(1, 1, (i, j) -> single.add(i + "," + j), false);
            assertEquals(List.of("0,0"), single);

            final int[] singleRow = new int[5];
            Matrices.forEachIndices(1, 5, (i, j) -> singleRow[j] = j * 2, false);
            assertArrayEquals(new int[] { 0, 2, 4, 6, 8 }, singleRow);

            final int[] singleCol = new int[5];
            Matrices.forEachIndices(5, 1, (i, j) -> singleCol[i] = i * 3, false);
            assertArrayEquals(new int[] { 0, 3, 6, 9, 12 }, singleCol);
        }

        @Test
        public void visitsSubregionInRowMajorOrderSequentiallyAndCoversAllCellsInParallel() {
            final List<String> rowMajor = new ArrayList<>();
            Matrices.forEachIndices(0, 5, 0, 2, (i, j) -> rowMajor.add(i + "," + j), false);
            assertEquals(List.of("0,0", "0,1", "1,0", "1,1", "2,0", "2,1", "3,0", "3,1", "4,0", "4,1"), rowMajor);

            final int[][] seq = new int[5][5];
            Matrices.forEachIndices(1, 3, 1, 4, (i, j) -> seq[i][j] = i * 10 + j, false);
            assertEquals(0, seq[0][0]);
            assertEquals(11, seq[1][1]);
            assertEquals(23, seq[2][3]);
            assertEquals(0, seq[3][1]);
            assertEquals(0, seq[1][4]);

            final int[][] singleCell = new int[10][10];
            Matrices.forEachIndices(5, 6, 5, 6, (i, j) -> singleCell[i][j] = 42, false);
            assertEquals(42, singleCell[5][5]);
            assertEquals(0, singleCell[4][5]);
            assertEquals(0, singleCell[5][4]);

            // Parallel subregion with more rows than columns and explicit inParallel=true under FORCE_OFF.
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            final Set<String> parallelPositions = ConcurrentHashMap.newKeySet();
            Matrices.forEachIndices(0, 5, 0, 2, (i, j) -> parallelPositions.add(i + "," + j), true);
            assertEquals(10, parallelPositions.size());

            final int[][] parallelGrid = new int[20][20];
            Matrices.forEachIndices(5, 15, 5, 15, (i, j) -> parallelGrid[i][j] = 1, true);
            for (int i = 5; i < 15; i++) {
                for (int j = 5; j < 15; j++) {
                    assertEquals(1, parallelGrid[i][j]);
                }
            }
            assertEquals(0, parallelGrid[0][0]);
            assertEquals(0, parallelGrid[19][19]);
        }

        @Test
        public void parallelCoversSkinnyShapes() {
            final int size = 10_000;
            final AtomicInteger rowVectorCount = new AtomicInteger();
            final AtomicInteger columnVectorCount = new AtomicInteger();
            final boolean[][] rowVectorSeen = new boolean[1][size];
            final boolean[][] columnVectorSeen = new boolean[size][1];

            Matrices.forEachIndices(1, size, (i, j) -> {
                rowVectorSeen[i][j] = true;
                rowVectorCount.incrementAndGet();
            }, true);
            Matrices.forEachIndices(size, 1, (i, j) -> {
                columnVectorSeen[i][j] = true;
                columnVectorCount.incrementAndGet();
            }, true);

            assertEquals(size, rowVectorCount.get());
            assertEquals(size, columnVectorCount.get());

            for (int k = 0; k < size; k++) {
                assertTrue(rowVectorSeen[0][k]);
                assertTrue(columnVectorSeen[k][0]);
            }
        }

        @Test
        public void emptyGridOrRangeDoesNotInvokeActionAndReturnsImmediatelyForHugeZeroDimension() {
            final AtomicInteger count = new AtomicInteger();
            Matrices.forEachIndices(0, 0, (i, j) -> count.incrementAndGet(), false);
            Matrices.forEachIndices(0, 5, (i, j) -> count.incrementAndGet(), false);
            Matrices.forEachIndices(5, 0, (i, j) -> count.incrementAndGet(), false);
            Matrices.forEachIndices(2, 2, 3, 3, (i, j) -> count.incrementAndGet(), false);
            assertEquals(0, count.get());

            final Duration timeout = Duration.ofSeconds(2);
            final int hugeDimension = Integer.MAX_VALUE;
            assertTimeoutPreemptively(timeout, () -> Matrices.forEachIndices(hugeDimension, 0, (i, j) -> {
                throw new AssertionError("zero-column traversal must not invoke the action");
            }, true));
            assertTimeoutPreemptively(timeout, () -> Matrices.forEachIndices(0, hugeDimension, (i, j) -> {
                throw new AssertionError("zero-row traversal must not invoke the action");
            }, true));
            assertTimeoutPreemptively(timeout, () -> assertEquals(0L, Matrices.mapIndices(hugeDimension, 0, (i, j) -> i + j, true).count()));
            assertTimeoutPreemptively(timeout, () -> assertEquals(0L, Matrices.mapIndices(0, hugeDimension, (i, j) -> i + j, true).count()));
            assertTimeoutPreemptively(timeout, () -> assertEquals(0L, Matrices.mapIndicesToInt(hugeDimension, 0, (i, j) -> i + j, true).count()));
            assertTimeoutPreemptively(timeout, () -> assertEquals(0L, Matrices.mapIndicesToInt(0, hugeDimension, (i, j) -> i + j, true).count()));
        }

        @Test
        public void rejectsNullActionAndInvalidDimensionsOrRanges() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachIndices(2, 3, (Throwables.IntBiConsumer<RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachIndices(0, 2, 0, 2, (Throwables.IntBiConsumer<RuntimeException>) null, false));

            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachIndices(-1, 2, 0, 2, (i, j) -> {
            }, false));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachIndices(5, 3, 0, 2, (i, j) -> {
            }, false));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachIndices(0, 2, 5, 3, (i, j) -> {
            }, false));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 1", "1, -1" })
        public void rejectsNegativeDimensionsWithExplicitMode(final int rows, final int columns) {
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachIndices(rows, columns, (i, j) -> {
                throw new AssertionError("Invalid dimensions must fail before visiting");
            }, false));
        }

        @Test
        public void aSmallForcedParallelRegionIsNotLimitedToTwoThreads() {
            assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED && Runtime.getRuntime().availableProcessors() > 2, "needs three parallel workers");
            final DoubleMatrix m = DoubleMatrix.random(16, 16, new Random(32));
            final DoubleMatrix copy = m.copy();
            final DoubleMatrix sum = Matrices.zip(List.of(m, m, m), (x, y) -> x + y);
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final ThreadGate map = new ThreadGate();
            assertEquals(copy, m.map(map::pass));
            assertTrue(map.threads.size() >= 3, "map: " + map.threads.size());

            final ThreadGate zip = new ThreadGate();
            assertEquals(sum, Matrices.zip(List.of(m, m, m), (x, y) -> zip.pass(x + y)));
            assertTrue(zip.threads.size() >= 3, "zip: " + zip.threads.size());

            final ThreadGate instance = new ThreadGate();
            m.forEachIndices((i, j) -> instance.pass(0));
            assertTrue(instance.threads.size() >= 3, "instance forEachIndices: " + instance.threads.size());

            final ThreadGate explicit = new ThreadGate();
            Matrices.forEachIndices(16, 16, (i, j) -> explicit.pass(0), true);
            assertTrue(explicit.threads.size() >= 3, "static forEachIndices: " + explicit.threads.size());
        }

        @Test
        public void callbackBlocksOfSmallRegionsCoverEveryCellOnceAndStayCoarseForLargeOnes() {
            assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");
            final int target = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;

            for (final int[] shape : new int[][] { { 1, 1 }, { 1, 31 }, { 1, 32 }, { 1, 900 }, { 2, 3 }, { 3, 5 }, { 3, 683 }, { 16, 16 }, { 31, 1 }, { 33, 2 },
                    { 900, 1 }, { 300, 300 } }) {
                for (final int cellCost : new int[] { 1, 3, 2000 }) {
                    final int rows = shape[0];
                    final int columns = shape[1];
                    final String label = rows + "x" + columns + " cost " + cellCost;
                    final AtomicInteger blocks = new AtomicInteger();
                    final AtomicIntegerArray visits = new AtomicIntegerArray(rows * columns);

                    Matrices.forEachCallbackBlock(5, 5 + rows, 7, 7 + columns, Double.BYTES, cellCost, (r0, r1, c0, c1) -> {
                        blocks.incrementAndGet();
                        for (int i = r0; i < r1; i++) {
                            for (int j = c0; j < c1; j++) {
                                visits.incrementAndGet((i - 5) * columns + j - 7);
                            }
                        }
                    });

                    for (int cell = 0; cell < visits.length(); cell++) {
                        assertEquals(1, visits.get(cell), label + " cell " + cell);
                    }
                    if ((long) rows * columns * cellCost <= (long) Matrices.MAX_CALLBACK_BATCH_CELLS * target) {
                        // Larger work is also split into batches, so its actions outnumber its tasks.
                        assertTrue(blocks.get() <= target, label + ": " + blocks.get() + " tasks");
                    }
                }
            }

            final AtomicInteger square = new AtomicInteger();
            Matrices.forEachCallbackBlock(16, 16, Double.BYTES, (r0, r1, c0, c1) -> square.incrementAndGet());
            assertEquals(16, square.get());
        }

        @Test
        public void aSmallCallbackRegionGetsAboutOneTaskPerProcessorWhateverItsCellCost() {
            assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");
            final int processors = Runtime.getRuntime().availableProcessors();
            final int aim = Math.min(64, Math.max(16, processors));

            // At cost 3, rounding 1,600 * 3 / 24 units up to 67 cells allowed only 23 tasks. The second
            // width leaves a remainder for every processor count, even where 1,600 divides evenly.
            for (final int columns : new int[] { 1600, 33 * aim - 1 }) {
                for (final int cellCost : new int[] { 1, 3 }) {
                    final AtomicInteger blocks = new AtomicInteger();
                    Matrices.forEachCallbackBlock(0, 1, 0, columns, Double.BYTES, cellCost, (r0, r1, c0, c1) -> blocks.incrementAndGet());

                    final String label = blocks.get() + " tasks for " + processors + " processors, " + columns + " columns, cost " + cellCost;
                    assertTrue(blocks.get() >= aim && blocks.get() <= 2 * aim, label);
                }
            }
        }

        @Test
        public void interruptingTheCallerFailsAParallelOperationButNotASequentialOne() {
            final IntMatrix m = IntMatrix.random(200, 200, new Random(33));
            final IntMatrix expected = m.map(v -> ~v);

            Thread.currentThread().interrupt();
            try {
                assertEquals(expected, m.map(v -> ~v));
            } finally {
                assertTrue(Thread.interrupted());
            }

            assumeTrue(parallelWorkersAvailable(), "needs parallel workers");
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final Thread caller = Thread.currentThread();
            final AtomicBoolean first = new AtomicBoolean(true);
            try {
                assertThrows(UncheckedInterruptedException.class, () -> m.map(v -> {
                    interruptOnce(caller, first);
                    return ~v;
                }));
            } finally {
                assertTrue(Thread.interrupted(), "the interrupt status must be restored");
            }

            assertEquals(expected, m.map(v -> ~v));
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        public void explicitlySequentialTraversalsPreserveTheInterruptUnderAnyPolicy(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final IntMatrix m = IntMatrix.wrap(new int[64][64]);
            final AtomicInteger visits = new AtomicInteger();

            Thread.currentThread().interrupt();
            try {
                Matrices.forEachIndices(0, 64, 0, 64, (i, j) -> visits.incrementAndGet(), false);
                assertTrue(Thread.currentThread().isInterrupted());
                assertEquals(64 * 64, visits.getAndSet(0));
                Matrices.forEachCartesianIndices(m, m, (i, j, k) -> visits.incrementAndGet(), false);
                assertTrue(Thread.currentThread().isInterrupted());
                assertEquals(64 * 64 * 64, visits.get());
            } finally {
                Thread.interrupted();
            }
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        public void interruptingTheCallerFailsAnExplicitlyParallelTraversalUnderAnyPolicy(final ParallelMode mode) {
            assumeTrue(parallelWorkersAvailable(), "needs parallel workers");
            Matrices.setParallelMode(mode);
            final IntMatrix m = IntMatrix.wrap(new int[64][64]);
            final Thread caller = Thread.currentThread();
            final AtomicBoolean firstPair = new AtomicBoolean(true);
            final AtomicBoolean firstTriple = new AtomicBoolean(true);
            final List<Runnable> traversals = List.of(() -> Matrices.forEachIndices(0, 64, 0, 64, (i, j) -> interruptOnce(caller, firstPair), true),
                    () -> Matrices.forEachCartesianIndices(m, m, (i, j, k) -> interruptOnce(caller, firstTriple), true));

            for (final Runnable traversal : traversals) {
                try {
                    assertThrows(UncheckedInterruptedException.class, traversal::run);
                    assertTrue(caller.isInterrupted(), "the interrupt status must be restored");
                } finally {
                    Thread.interrupted();
                }
            }
        }

        @Test
        public void aFailingCallbackCancelsBothRowGroupsAndWideColumnBands() {
            final int end = Integer.MAX_VALUE;
            final int limit = Matrices.MAX_CALLBACK_BATCH_CELLS;
            for (final int width : new int[] { 1, 17, limit, limit + 1 }) {
                final var traversal = new Matrices.ParallelIndexTraversal();
                final IOException failure = new IOException("callback");
                final AtomicInteger batches = new AtomicInteger();
                traversal.visitCallbackBlock(end - limit - 1, end, end - width, end, limit, (r0, r1, c0, c1) -> {
                    assertEquals(1, batches.incrementAndGet());
                    assertTrue((long) (r1 - r0) * (c1 - c0) <= limit);
                    // Simulate another worker failing while this worker is inside the first batch.
                    assertSame(failure, assertThrows(IOException.class, () -> traversal.visitCallbackBlock(0, 1, 0, 1, limit, (a, b, c, d) -> {
                        throw failure;
                    })));
                });
                assertEquals(1, batches.get());
            }
        }

        @Test
        public void callbackBatchesCoverEveryCellOnceIncludingTheLastPartialRowOrColumn() {
            final int limit = Matrices.MAX_CALLBACK_BATCH_CELLS;
            for (final int width : new int[] { 7, limit, limit + 3 }) {
                final int height = width == 7 ? limit : 3;
                final int r = Integer.MAX_VALUE - height;
                final int c = Integer.MAX_VALUE - width;
                final AtomicInteger next = new AtomicInteger();
                new Matrices.ParallelIndexTraversal().visitCallbackBlock(r, r + height, c, c + width, limit, (r0, r1, c0, c1) -> {
                    assertTrue((long) (r1 - r0) * (c1 - c0) <= limit);
                    for (int i = r0; i < r1; i++) {
                        for (int j = c0; j < c1; j++) {
                            assertEquals(next.getAndIncrement(), (i - r) * width + (j - c));
                        }
                    }
                });
                assertEquals(height * width, next.get());
            }
        }

        @Test
        public void expensiveFoldsLimitWorkEvenWhenTheGridAloneWouldSkipBatching() {
            final int rows = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 1;
            for (final int cost : new int[] { 1000, Integer.MAX_VALUE }) {
                final int limit = Math.max(1, Matrices.MAX_CALLBACK_BATCH_CELLS / cost);
                final int columns = 37;
                final AtomicIntegerArray visits = new AtomicIntegerArray(rows * columns);
                Matrices.forEachCallbackBlock(0, rows, 0, columns, Integer.BYTES, cost, (r0, r1, c0, c1) -> {
                    assertTrue((r1 - r0) * (c1 - c0) <= limit);
                    for (int i = r0; i < r1; i++) {
                        for (int j = c0; j < c1; j++) {
                            visits.incrementAndGet(i * columns + j);
                        }
                    }
                });
                for (int i = 0; i < visits.length(); i++) {
                    assertEquals(1, visits.get(i));
                }
            }
        }

        @Test
        public void overflowingCallbackWorkStillChecksForFailureAfterOneExpensiveCell() {
            final IllegalStateException failure = new IllegalStateException("stop");
            assertThrows(IllegalStateException.class,
                    () -> Matrices.forEachCallbackBlock(0, 1 << 30, 0, 1 << 30, Integer.BYTES, Integer.MAX_VALUE, (r0, r1, c0, c1) -> {
                        assertEquals(r0 + 1, r1);
                        assertEquals(c0 + 1, c1);
                        throw failure;
                    }));
        }

        @Test
        public void dispatcherSplitsAGroupJustAboveTheBatchingThresholdOnAnyProcessorCount() {
            final int rows = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 1;
            final int columns = Matrices.MAX_CALLBACK_BATCH_CELLS;
            final AtomicIntegerArray visits = new AtomicIntegerArray(rows);
            Matrices.forEachCallbackBlock(rows, columns, Integer.BYTES, (r0, r1, c0, c1) -> {
                assertEquals(r0 + 1, r1);
                assertEquals(0, c0);
                assertEquals(columns, c1);
                visits.incrementAndGet(r0);
            });
            for (int i = 0; i < rows; i++) {
                assertEquals(1, visits.get(i));
            }
        }

        @Test
        public void largeMapsUpdatesAndZipsCanReuseRowsAcrossBatches() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final int width = (1 << 20) + 97;
            final IntMatrix values = IntMatrix.range(0, width);
            final IntMatrix mapped = values.map(x -> x + 2);
            values.updateAll(x -> x + 1);
            final IntMatrix combined = Matrices.zip(List.of(values, mapped), Integer::sum);
            final IntMatrix restored = combined.zipWith(values, (left, right) -> left - right);
            assertEquals(mapped, restored);
            for (int i = 0; i < width; i++) {
                assertEquals(2 * i + 3, combined.get(0, i));
            }
        }

        @Test
        public void callbackFailureStopsAnAlreadyRunningBlockAtTheNextBatch() {
            final var traversal = new Matrices.ParallelIndexTraversal();
            final IOException failure = new IOException("stop");
            final AtomicInteger calls = new AtomicInteger();
            final int end = Integer.MAX_VALUE;
            traversal.visitBlock(0, 2, end - 100000, end, (i, j) -> {
                if (calls.incrementAndGet() == 1) {
                    assertSame(failure, assertThrows(IOException.class, () -> traversal.visitBlock(2, 4, 0, 1, (x, y) -> {
                        throw failure;
                    })));
                }
            });
            assertTrue(calls.get() > 0 && calls.get() <= 1024);
            traversal.visitBlock(4, 6, 0, 1, (i, j) -> {
                throw new AssertionError("started a block after cancellation");
            });
        }

        @Test
        public void errorsAlsoCancelTheInnerAndOuterLoopsOfAProduct() {
            final var traversal = new Matrices.ParallelIndexTraversal();
            final AssertionError failure = new AssertionError("stop");
            final AtomicInteger calls = new AtomicInteger();
            traversal.visitProduct(1, 3, 4, 100000, Matrices.ProductOrder.IJK, (x, y, z) -> {
                if (calls.incrementAndGet() == 1) {
                    assertSame(failure, assertThrows(AssertionError.class, () -> traversal.visitProduct(0, 1, 5, 8, Matrices.ProductOrder.JIK, (i, j, k) -> {
                        throw failure;
                    })));
                }
            });
            assertTrue(calls.get() > 0 && calls.get() <= 1024);
        }

        @Test
        public void aFailureOutsideTheJavaExceptionHierarchyAlsoStopsOtherBatches() {
            final Throwable failure = new Throwable("callback");
            final var indices = new Matrices.ParallelIndexTraversal();
            final var product = new Matrices.ParallelIndexTraversal();
            final var blocks = new Matrices.ParallelIndexTraversal();

            assertSame(failure, assertThrows(Throwable.class, () -> indices.visitBlock(0, 1, 0, 1, (i, j) -> throwUnchecked(failure))));
            assertSame(failure,
                    assertThrows(Throwable.class, () -> product.visitProduct(0, 1, 1, 1, Matrices.ProductOrder.IJK, (i, j, k) -> throwUnchecked(failure))));
            assertSame(failure, assertThrows(Throwable.class, () -> blocks.visitCallbackBlock(0, 1, 0, 1, 1, (r0, r1, c0, c1) -> throwUnchecked(failure))));

            // Run the next batch explicitly so the check is independent of thread scheduling.
            final AtomicInteger calls = new AtomicInteger();
            indices.visitBlock(1, 2, 0, 1, (i, j) -> calls.incrementAndGet());
            product.visitProduct(1, 2, 1, 1, Matrices.ProductOrder.IJK, (i, j, k) -> calls.incrementAndGet());
            blocks.visitCallbackBlock(1, 2, 0, 1, 1, (r0, r1, c0, c1) -> calls.incrementAndGet());
            assertEquals(0, calls.get());
        }

        @Test
        public void aBatchNearTheLargestIndexIncludesEveryPositionExactlyOnce() {
            final int end = Integer.MAX_VALUE;
            final int start = end - 2051;
            final AtomicIntegerArray visits = new AtomicIntegerArray(end - start);
            Matrices.forEachIndices(end - 1, end, start, end, (i, j) -> {
                assertEquals(end - 1, i);
                visits.incrementAndGet(j - start);
            }, true);
            for (int j = 0; j < visits.length(); j++) {
                assertEquals(1, visits.get(j));
            }
        }

        @Test
        public void staticForEachIndicesInParallelVisitsEveryPositionExactlyOnce() {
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
            assertThrows(IOException.class, () -> Matrices.forEachIndices(3, 5000, (i, j) -> {
                if (i == 2 && j == 4999) {
                    throw new IOException("x");
                }
            }, true));
        }
    }

    @Nested
    class MapIndicesTests {

        @Test
        public void mapsFullGridAndSubregionsSequentiallyAndInParallel() {
            assertEquals(List.of("0,0", "0,1", "0,2", "1,0", "1,1", "1,2"), Matrices.mapIndices(2, 3, (i, j) -> i + "," + j, false).toList());

            final List<Integer> parallelResults = Matrices.mapIndices(3, 2, (i, j) -> i * 10 + j, true).sorted().toList();
            assertEquals(List.of(0, 1, 10, 11, 20, 21), parallelResults);

            assertEquals(List.of("1,1", "1,2", "2,1", "2,2"), Matrices.mapIndices(1, 3, 1, 3, (i, j) -> i + "," + j, false).toList());
            assertEquals(8, Matrices.mapIndices(0, 4, 0, 2, (i, j) -> i * 10 + j, true).toList().size());

            final List<Integer> large = Matrices.mapIndices(10, 20, (i, j) -> i * 100 + j, false).toList();
            assertEquals(200, large.size());
            assertEquals(0, large.get(0));
            assertEquals(919, large.get(199));

            assertEquals(List.of(0), Matrices.mapIndices(1, 1, (i, j) -> i * 10 + j, false).toList());
            assertEquals(List.of(), Matrices.mapIndices(0, 0, (i, j) -> i + "," + j, false).toList());
        }

        @Test
        public void parallelThinRegionsProduceSameContentAsSequential() {
            final List<String> wideSequential = Matrices.mapIndices(0, 2, 0, 40, (i, j) -> i + "," + j, false).sorted().toList();
            final List<String> wideParallel = Matrices.mapIndices(0, 2, 0, 40, (i, j) -> i + "," + j, true).sorted().toList();
            assertEquals(wideSequential, wideParallel);

            final List<String> tallSequential = Matrices.mapIndices(0, 40, 0, 2, (i, j) -> i + "," + j, false).sorted().toList();
            final List<String> tallParallel = Matrices.mapIndices(0, 40, 0, 2, (i, j) -> i + "," + j, true).sorted().toList();
            assertEquals(tallSequential, tallParallel);

            final int[] rowSequential = Matrices.mapIndicesToInt(0, 1, 0, 50, (i, j) -> i * 100 + j, false).sorted().toArray();
            final int[] rowParallel = Matrices.mapIndicesToInt(0, 1, 0, 50, (i, j) -> i * 100 + j, true).sorted().toArray();
            assertArrayEquals(rowSequential, rowParallel);

            final int[] columnSequential = Matrices.mapIndicesToInt(0, 50, 0, 1, (i, j) -> i * 100 + j, false).sorted().toArray();
            final int[] columnParallel = Matrices.mapIndicesToInt(0, 50, 0, 1, (i, j) -> i * 100 + j, true).sorted().toArray();
            assertArrayEquals(columnSequential, columnParallel);
        }

        @Test
        public void indexedStreamsBypassMappersForLongCountsAndDirectAdvancesInBothModes() {
            final int dimension = 65_536;
            final long total = (long) dimension * dimension;
            for (final boolean parallel : new boolean[] { false, true }) {
                final AtomicInteger calls = new AtomicInteger();
                final Throwables.IntBiFunction<Integer, RuntimeException> objectMapper = (i, j) -> {
                    calls.incrementAndGet();
                    return j;
                };
                final Throwables.IntBinaryOperator<RuntimeException> intMapper = (i, j) -> {
                    calls.incrementAndGet();
                    return j;
                };
                assertEquals(total, Matrices.mapIndices(dimension, dimension, objectMapper, parallel).count());
                assertEquals(total, Matrices.mapIndicesToInt(dimension, dimension, intMapper, parallel).count());
                assertEquals(0, calls.get());
                try (Stream<Integer> stream = Matrices.mapIndices(dimension, dimension, objectMapper, parallel)) {
                    final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                    iterator.advance(total - 2);
                    assertEquals(0, calls.get());
                    assertEquals(dimension - 2, iterator.next());
                    assertEquals(dimension - 1, iterator.next());
                    assertFalse(iterator.hasNext());
                }
                assertEquals(2, calls.get());
                try (IntStream stream = Matrices.mapIndicesToInt(dimension, dimension, intMapper, parallel)) {
                    final IntIteratorEx iterator = (IntIteratorEx) matrixIterator(stream);
                    iterator.advance(total - 2);
                    assertEquals(2, calls.get());
                    assertEquals(dimension - 2, iterator.nextInt());
                    assertEquals(dimension - 1, iterator.nextInt());
                    assertFalse(iterator.hasNext());
                }
                assertEquals(4, calls.get());
                assertEquals(List.of("2,5", "3,3", "3,4", "3,5"), Matrices.mapIndices(2, 4, 3, 6, (i, j) -> i + "," + j, parallel).skip(2).toList());
            }
        }

        @Test
        public void streamsAreLazyAndSequentialOrderIsRowMajor() {
            final AtomicInteger calls = new AtomicInteger();
            final Stream<String> mapped = Matrices.mapIndices(3, 2, (i, j) -> {
                calls.incrementAndGet();
                return i + "," + j;
            }, false);
            assertEquals(0, calls.get());
            assertEquals(List.of("0,0"), mapped.limit(1).toList());
            assertEquals(1, calls.get());

            assertEquals(List.of("0,0", "0,1", "1,0", "1,1", "2,0", "2,1"), Matrices.mapIndices(3, 2, (i, j) -> i + "," + j, false).toList());

            final AtomicInteger intCalls = new AtomicInteger();
            final IntStream ints = Matrices.mapIndicesToInt(3, 2, (i, j) -> {
                intCalls.incrementAndGet();
                return i * 10 + j;
            }, false);
            assertEquals(0, intCalls.get());
            assertArrayEquals(new int[] { 0 }, ints.limit(1).toArray());
            assertEquals(1, intCalls.get());

            final Stream<Integer> deferredFailure = Matrices.mapIndices(1, 1, (Throwables.IntBiFunction<Integer, IOException>) (i, j) -> {
                throw new IOException("boom");
            }, false);
            assertThrows(RuntimeException.class, deferredFailure::toList);
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 6, Long.MAX_VALUE })
        public void directAdvanceClampsAndSkipsMapperCalls(final long amount) {
            final AtomicInteger calls = new AtomicInteger();
            try (var stream = Matrices.mapIndices(2, 3, (i, j) -> {
                calls.incrementAndGet();
                return i * 3 + j;
            }, false)) {
                final var iterator = matrixIterator(stream);
                iterator.advance(amount);
                assertEquals(0, calls.get());
                final int skipped = (int) Math.max(0, Math.min(amount, 6));
                if (skipped < 6) {
                    assertTrue(iterator.hasNext());
                    assertEquals(skipped, iterator.next());
                    assertEquals(1, calls.get());
                }
                assertEquals(Math.max(0, 5 - skipped), iterator.count());
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        public void emptyIndexStreamsRetainRequestedExecutionMode() {
            for (final boolean inParallel : new boolean[] { false, true }) {
                for (final int[] shape : new int[][] { { 0, 0 }, { 0, 3 }, { 3, 0 } }) {
                    final boolean expectedParallel = inParallel && Matrices.IS_PARALLEL_STREAM_SUPPORTED;
                    final Throwables.IntBiFunction<Integer, RuntimeException> mapper = (i, j) -> {
                        throw new AssertionError("An empty grid must not invoke its mapper");
                    };
                    final Throwables.IntBinaryOperator<RuntimeException> intMapper = (i, j) -> {
                        throw new AssertionError("An empty grid must not invoke its mapper");
                    };

                    try (Stream<Integer> objects = Matrices.mapIndices(shape[0], shape[1], mapper, inParallel);
                         Stream<Integer> objectRegion = Matrices.mapIndices(2, 2 + shape[0], 4, 4 + shape[1], mapper, inParallel);
                         IntStream ints = Matrices.mapIndicesToInt(shape[0], shape[1], intMapper, inParallel);
                         IntStream intRegion = Matrices.mapIndicesToInt(2, 2 + shape[0], 4, 4 + shape[1], intMapper, inParallel)) {
                        assertEquals(expectedParallel, objects.isParallel());
                        assertEquals(expectedParallel, objectRegion.isParallel());
                        assertEquals(expectedParallel, ints.isParallel());
                        assertEquals(expectedParallel, intRegion.isParallel());
                        assertEquals(0L, objects.count());
                        assertEquals(0L, objectRegion.count());
                        assertEquals(0L, ints.count());
                        assertEquals(0L, intRegion.count());
                    }

                    try (Stream<Integer> objects = Matrices.mapIndices(shape[0], shape[1], mapper, inParallel);
                         Stream<Integer> objectRegion = Matrices.mapIndices(2, 2 + shape[0], 4, 4 + shape[1], mapper, inParallel);
                         IntStream ints = Matrices.mapIndicesToInt(shape[0], shape[1], intMapper, inParallel);
                         IntStream intRegion = Matrices.mapIndicesToInt(2, 2 + shape[0], 4, 4 + shape[1], intMapper, inParallel)) {
                        final var objectIterator = matrixIterator(objects);
                        final var objectRegionIterator = matrixIterator(objectRegion);
                        final var intIterator = (IntIteratorEx) matrixIterator(ints);
                        final var intRegionIterator = (IntIteratorEx) matrixIterator(intRegion);
                        assertFalse(objectIterator.hasNext());
                        assertFalse(objectRegionIterator.hasNext());
                        assertFalse(intIterator.hasNext());
                        assertFalse(intRegionIterator.hasNext());
                        assertThrows(NoSuchElementException.class, objectIterator::next);
                        assertThrows(NoSuchElementException.class, objectRegionIterator::next);
                        assertThrows(NoSuchElementException.class, intIterator::nextInt);
                        assertThrows(NoSuchElementException.class, intRegionIterator::nextInt);
                    }
                }
            }
        }

        @Test
        public void cursorsRemainLazyAndExceptionsStayDeferred() {
            for (final boolean parallel : new boolean[] { false, true }) {
                final AtomicInteger calls = new AtomicInteger();
                try (Stream<Integer> stream = Matrices.mapIndices(2, 2, (i, j) -> {
                    calls.incrementAndGet();
                    return i * 2 + j;
                }, parallel)) {
                    final var iterator = matrixIterator(stream);
                    assertTrue(iterator.hasNext());
                    assertEquals(0, calls.get());
                    assertEquals(0, iterator.next());
                    assertEquals(3, iterator.count());
                    assertEquals(1, calls.get());
                    assertFalse(iterator.hasNext());
                    assertThrows(NoSuchElementException.class, iterator::next);
                }
                final IOException checked = new IOException("deferred");
                final RuntimeException runtime = new IllegalStateException("same-instance");
                try (Stream<Integer> stream = Matrices.mapIndices(1, 1, (Throwables.IntBiFunction<Integer, IOException>) (i, j) -> {
                    throw checked;
                }, parallel)) {
                    assertSame(checked, assertThrows(RuntimeException.class, stream::toList).getCause());
                }
                try (IntStream stream = Matrices.mapIndicesToInt(1, 1, (i, j) -> {
                    throw runtime;
                }, parallel)) {
                    assertSame(runtime, assertThrows(RuntimeException.class, stream::toArray));
                }
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void exhaustedIteratorsReportTheFamilyNoSuchElementMessage() {
            try (var objectStream = Matrices.mapIndices(1, 2, (i, j) -> i + j, false);
                 var intStream = Matrices.mapIndicesToInt(2, 1, (i, j) -> i + j, false);
                 var regionStream = Matrices.mapIndices(1, 3, 2, 4, (i, j) -> i + "," + j, false).skip(4)) {
                final Iterator<Integer> objects = objectStream.iterator();
                objects.next();
                objects.next();
                assertEquals(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX, assertThrows(NoSuchElementException.class, objects::next).getMessage());

                final IntIterator ints = intStream.iterator();
                ints.nextInt();
                ints.nextInt();
                assertEquals(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX, assertThrows(NoSuchElementException.class, ints::nextInt).getMessage());

                final Iterator<String> region = regionStream.iterator();
                assertEquals(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX, assertThrows(NoSuchElementException.class, region::next).getMessage());
            }
        }

        @Test
        public void indexMappersPreserveRuntimeWrappersAndConsumeOnlyThroughTheFailedPosition() {
            final UndeclaredThrowableException failure = new UndeclaredThrowableException(new IllegalStateException("cause"));

            for (final boolean parallel : new boolean[] { false, true }) {
                try (var stream = Matrices.mapIndices(1, 4, (i, j) -> {
                    if (j != 3) {
                        throw failure;
                    }
                    return j;
                }, parallel)) {
                    final var it = matrixIterator(stream);
                    assertSame(failure, assertThrows(RuntimeException.class, it::next));
                    assertSame(failure, assertThrows(RuntimeException.class, it::toList));
                    assertSame(failure, assertThrows(RuntimeException.class, () -> it.toArray(new Integer[0])));
                    assertEquals(3, it.next());
                }

                try (var stream = Matrices.mapIndicesToInt(1, 5, (i, j) -> {
                    if (j == 0 || j == 1 || j == 3) {
                        throw failure;
                    }
                    return j;
                }, parallel)) {
                    final var it = (IntIteratorEx) matrixIterator(stream);
                    assertSame(failure, assertThrows(RuntimeException.class, it::nextInt));
                    assertSame(failure, assertThrows(RuntimeException.class, it::toArray));
                    assertSame(failure, assertThrows(RuntimeException.class, it::toArray));
                    assertArrayEquals(new int[] { 4 }, it.toArray());
                }
            }
        }

        @Test
        public void indexMappersKeepCheckedWrappersAsTheDirectCause() {
            final IllegalStateException cause = new IllegalStateException("cause");
            for (final Exception failure : List.of(new InvocationTargetException(cause), new ExecutionException(cause))) {
                try (var stream = Matrices.mapIndices(1, 1, (i, j) -> {
                    throw failure;
                }, false)) {
                    assertSame(failure, assertThrows(RuntimeException.class, stream::toList).getCause());
                }
                try (var stream = Matrices.mapIndicesToInt(1, 1, (i, j) -> {
                    throw failure;
                }, false)) {
                    assertSame(failure, assertThrows(RuntimeException.class, stream::toArray).getCause());
                }
            }
        }

        @Test
        public void onlyDirectMapperInterruptionSetsTheConsumingThreadsInterruptFlag() {
            final InterruptedException interrupted = new InterruptedException("mapper");
            final boolean alreadyInterrupted = Thread.interrupted();
            try {
                for (final Exception failure : List.of(interrupted, new InvocationTargetException(interrupted), new ExecutionException(interrupted))) {
                    try (var stream = Matrices.mapIndices(1, 1, (i, j) -> {
                        throw failure;
                    }, false)) {
                        assertSame(failure, assertThrows(RuntimeException.class, stream::toList).getCause());
                        assertEquals(failure == interrupted, Thread.interrupted());
                    }
                    try (var stream = Matrices.mapIndicesToInt(1, 1, (i, j) -> {
                        throw failure;
                    }, false)) {
                        assertSame(failure, assertThrows(RuntimeException.class, stream::toArray).getCause());
                        assertEquals(failure == interrupted, Thread.interrupted());
                    }
                }
            } finally {
                Thread.interrupted();
                if (alreadyInterrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Test
        public void skippingFromTheMiddleOfAWideRowUsesLongOffsetsAndPreservesTheOrigin() {
            final int end = Integer.MAX_VALUE;
            final int start = 12;
            final long width = end - start;
            try (var objects = Matrices.mapIndices(1, end, start, end, (i, j) -> List.of(i, j), false);
                 var ints = Matrices.mapIndicesToInt(1, end, start, end, (i, j) -> i ^ j, false)) {
                final var obj = matrixIterator(objects);
                final var primitive = (IntIteratorEx) matrixIterator(ints);
                obj.advance(width - 2);
                primitive.advance(width - 2);
                assertEquals(List.of(1, end - 2), obj.next());
                assertEquals(1 ^ (end - 2), primitive.nextInt());

                final long skip = (end - 3L) * width + 2;
                obj.advance(skip);
                primitive.advance(skip);
                assertEquals(List.of(end - 1, start + 1), obj.next());
                assertEquals((end - 1) ^ (start + 1), primitive.nextInt());
                assertEquals(width - 2, obj.count());
                primitive.advance(Long.MAX_VALUE);
                assertEquals(0, primitive.count());
                assertThrows(NoSuchElementException.class, obj::next);
                assertThrows(NoSuchElementException.class, primitive::nextInt);
            }
        }

        @Test
        public void rejectedArrayStoresConsumeTheOffendingValueAndKeepTheRemainingRow() {
            for (final int capacity : new int[] { 0, 1, 4, 9 }) {
                final List<Integer> visited = new ArrayList<>();
                try (var stream = Matrices.<Number> mapIndices(3, 5, 5, 7, (i, j) -> {
                    final int pos = (i - 3) * 2 + j - 5;
                    visited.add(pos);
                    if (pos == 0) {
                        return null;
                    }
                    if (pos == 1) {
                        return 1.5;
                    }
                    return pos;
                }, false)) {
                    final var iterator = matrixIterator(stream);
                    assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
                    assertTrue(visited.isEmpty());
                    assertThrows(ArrayStoreException.class, () -> iterator.toArray(new Integer[capacity]));
                    assertEquals(List.of(0, 1), visited);
                    final Integer[] target = { -1, -1, -1, -1 };
                    assertSame(target, iterator.toArray(target));
                    assertEquals(Arrays.asList(2, 3, null, -1), Arrays.asList(target));
                    assertEquals(List.of(0, 1, 2, 3), visited);
                    assertTrue(iterator.toList().isEmpty());
                }
            }
        }

        @Test
        public void checkedFailureNeedsNeitherFormattingNorUnwrapping() {
            final Exception failure = new Exception() {
                @Override
                public String toString() {
                    throw new AssertionError("must not format user exceptions");
                }
            };
            for (final boolean parallel : new boolean[] { false, true }) {
                try (var objects = Matrices.mapIndices(2, 2, (i, j) -> {
                    throw failure;
                }, parallel);
                     var ints = Matrices.mapIndicesToInt(2, 2, (i, j) -> {
                         throw failure;
                     }, parallel)) {
                    assertSame(failure, assertThrows(RuntimeException.class, objects::toList).getCause());
                    assertSame(failure, assertThrows(RuntimeException.class, ints::toIntList).getCause());
                }
            }
        }

        @Test
        public void wrapsCheckedExceptionAndRejectsNullMapperOrInvalidRange() {
            final RuntimeException ex = assertThrows(RuntimeException.class, () -> Matrices.mapIndices(2, 2, (i, j) -> {
                if (i == 1 && j == 0) {
                    throw new IOException("boom");
                }
                return i + "," + j;
            }, false).toList());
            assertInstanceOf(IOException.class, ex.getCause());

            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndices(2, 3, (Throwables.IntBiFunction<String, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.mapIndices(0, 2, 0, 3, (Throwables.IntBiFunction<String, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndicesToInt(2, 3, (Throwables.IntBinaryOperator<RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.mapIndicesToInt(0, 2, 0, 3, (Throwables.IntBinaryOperator<RuntimeException>) null, false));

            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.mapIndices(-1, 2, 0, 2, (i, j) -> i + j, false));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.mapIndices(5, 3, 0, 2, (i, j) -> "test", false));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 1", "1, -1" })
        public void rejectsNegativeDimensionsWithExplicitMode(final int rows, final int columns) {
            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndices(rows, columns, (i, j) -> i + "," + j, false));
        }

        @Test
        public void tracksSequentialRowColAndAdvancesAcrossRowWraps() {
            final ObjIteratorEx<String> objIt = (ObjIteratorEx<String>) Matrices.mapIndices(2, 5, 1, 4, (r, c) -> r + ":" + c, false).iterator();
            objIt.advance(0);
            objIt.advance(-1);
            assertEquals("2:1", objIt.next());
            objIt.advance(3); // skips 2:2, 2:3, 3:1 -> lands on 3:2
            assertEquals("3:2", objIt.next());
            assertEquals("3:3", objIt.next());
            assertEquals("4:1", objIt.next());
            assertEquals(2L, objIt.count());
            assertFalse(objIt.hasNext());
            assertThrows(NoSuchElementException.class, objIt::next);

            final IntIteratorEx intIt = (IntIteratorEx) Matrices.mapIndicesToInt(1, 4, 2, 5, (r, c) -> r * 10 + c, false).iterator();
            assertEquals(12, intIt.nextInt());
            intIt.advance(4); // skips 13, 14, 22, 23 -> lands on 24
            assertEquals(24, intIt.nextInt());
            assertArrayEquals(new int[] { 32, 33, 34 }, intIt.toArray());
            assertFalse(intIt.hasNext());
            assertThrows(NoSuchElementException.class, intIt::nextInt);
        }

        @Test
        public void optimizesToArrayToListAndDoesNotRetainMapperWhenEmpty() throws Exception {
            final Object marker = new Object();
            final Throwables.IntBiFunction<String, RuntimeException> objMapper = (r, c) -> marker.toString() + r + ":" + c;
            final Throwables.IntBinaryOperator<RuntimeException> intMapper = (r, c) -> marker.hashCode() + r * 10 + c;

            // Empty region must not retain mapper or marker.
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

        @Test
        @SuppressWarnings("unchecked")
        public void iteratorToArrayFillsSizesAndReportsFailuresLikeRepeatedNext() {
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
        @SuppressWarnings("unchecked")
        public void bulkOperationsReportEarlyMapperFailureOnHugeGridBeforeAllocating() {
            final IllegalStateException failure = assertThrows(IllegalStateException.class, () -> Matrices.mapIndices(1, 30_000_000, (i, j) -> {
                throw new IllegalStateException("mapper failed at " + j);
            }, false).iterator().toList());
            assertEquals("mapper failed at 0", failure.getMessage());

            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            if (threads != null) {
                final long bytes = allocatedBytes(threads, () -> assertThrows(IllegalStateException.class, () -> Matrices.mapIndices(1, 30_000_000, (i, j) -> {
                    throw new IllegalStateException("x");
                }, false).iterator().toList()));
                assertTrue(bytes < 4_000_000, "toList reserved " + bytes + " bytes before the first mapper call");

                final long intBytes = allocatedBytes(threads,
                        () -> assertThrows(IllegalStateException.class, () -> Matrices.mapIndicesToInt(1, 30_000_000, (i, j) -> {
                            throw new IllegalStateException("x");
                        }, false).iterator().toArray()));
                assertTrue(intBytes < 4_000_000, "int toArray reserved " + intBytes + " bytes before the first mapper call");

                final long arrayBytes = allocatedBytes(threads,
                        () -> assertThrows(IllegalStateException.class, () -> Matrices.mapIndices(1, 30_000_000, (i, j) -> {
                            throw new IllegalStateException("x");
                        }, false).iterator().toArray(new Object[0])));
                assertTrue(arrayBytes < 4_000_000, "toArray(A[]) reserved " + arrayBytes + " bytes before the first mapper call");
            }

            // A successful call far above the old 65,536-element initial-capacity cap allocates the result once, at its exact size.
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

            assertEquals(List.of(0, 1, 2, 10, 11, 12), Matrices.mapIndices(2, 3, (i, j) -> i * 10 + j, false).iterator().toList());
            assertArrayEquals(new int[] { 0, 1, 2, 10, 11, 12 }, Matrices.mapIndicesToInt(2, 3, (i, j) -> i * 10 + j, false).iterator().toArray());
            assertArrayEquals(new int[0], Matrices.mapIndicesToInt(0, 3, (i, j) -> i, false).iterator().toArray());
        }

        @Test
        @SuppressWarnings({ "unchecked", "rawtypes" })
        public void bulkOperationsPublishCursorBeforeEachMapperCall() {
            final Iterator[] self = new Iterator[1];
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

        @Test
        @SuppressWarnings("unchecked")
        public void toArrayFailsFastBeforeLargeAllocationAndReleasesClosuresOnExhaustion() throws Exception {
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();
            if (threads != null) {
                final long bytes = allocatedBytes(threads, () -> assertThrows(ArrayStoreException.class,
                        () -> Matrices.mapIndices(1, 10_000_000, (i, j) -> i + j, false).iterator().toArray(new String[0])));
                assertTrue(bytes < 512_000, "mapIndices.toArray(String[]) allocated " + bytes + " bytes before checking compatibility");
            }

            final Object payload = new Object();
            final ObjIteratorEx<Object> exhaustedMapIt = (ObjIteratorEx<Object>) Matrices.mapIndices(1, 2, (i, j) -> payload, false).iterator();
            assertTrue(retains(exhaustedMapIt, payload));
            assertEquals(2L, exhaustedMapIt.count());
            assertFalse(retains(exhaustedMapIt, payload));

            final IntIteratorEx exhaustedIntIt = (IntIteratorEx) Matrices.mapIndicesToInt(1, 2, (i, j) -> payload.hashCode(), false).iterator();
            assertTrue(retains(exhaustedIntIt, payload));
            assertEquals(2, exhaustedIntIt.toArray().length);
            assertFalse(retains(exhaustedIntIt, payload));
        }
    }

    @Nested
    class MapIndicesToIntTests {

        @Test
        public void mapsFullGridAndSubregionsSequentiallyAndInParallel() {
            assertArrayEquals(new int[] { 0, 1, 2, 10, 11, 12 }, Matrices.mapIndicesToInt(2, 3, (i, j) -> i * 10 + j, false).toArray());
            assertArrayEquals(new int[] { 11, 12, 21, 22 }, Matrices.mapIndicesToInt(1, 3, 1, 3, (i, j) -> i * 10 + j, false).toArray());
            assertEquals(10, Matrices.mapIndicesToInt(0, 5, 0, 2, (i, j) -> i + j, false).toArray().length);
            assertEquals(10, Matrices.mapIndicesToInt(0, 5, 0, 2, (i, j) -> i * j, true).toArray().length);
            assertEquals(200, Matrices.mapIndicesToInt(10, 20, (i, j) -> i * 100 + j, false).toArray().length);
            assertEquals(25, Matrices.mapIndicesToInt(5, 5, (i, j) -> i + j, true).count());
            assertEquals(0, Matrices.mapIndicesToInt(0, 0, (i, j) -> i + j, false).toArray().length);
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 6, Long.MAX_VALUE })
        public void directAdvanceClampsAndSkipsMapperCalls(final long amount) {
            final AtomicInteger calls = new AtomicInteger();
            try (var stream = Matrices.mapIndicesToInt(2, 3, (i, j) -> {
                calls.incrementAndGet();
                return i * 3 + j;
            }, false)) {
                final var iterator = (IntIteratorEx) matrixIterator(stream);
                iterator.advance(amount);
                assertEquals(0, calls.get());
                final int skipped = (int) Math.max(0, Math.min(amount, 6));
                if (skipped < 6) {
                    assertTrue(iterator.hasNext());
                    assertEquals(skipped, iterator.nextInt());
                    assertEquals(1, calls.get());
                }
                assertEquals(Math.max(0, 5 - skipped), iterator.count());
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        public void primitiveBulkFailureCommitsOnlyThePositionsObservedByTheMapper() {
            for (final int width : new int[] { 1, 2, 3, 33 }) {
                final int limit = width * 4;
                for (int failAt = 1; failAt < limit; failAt++) {
                    final int rejected = failAt;
                    final AtomicReference<IntIteratorEx> owner = new AtomicReference<>();
                    final AssertionError failure = new AssertionError("stop");
                    try (var stream = Matrices.mapIndicesToInt(7, 11, 5, 5 + width, (i, j) -> {
                        final int pos = (i - 7) * width + j - 5;
                        assertEquals(pos + 1 < limit, owner.get().hasNext());
                        if (pos == rejected) {
                            throw failure;
                        }
                        return pos;
                    }, false)) {
                        final var iterator = (IntIteratorEx) matrixIterator(stream);
                        owner.set(iterator);
                        assertEquals(0, iterator.nextInt());
                        assertSame(failure, assertThrows(AssertionError.class, iterator::toArray));
                        assertArrayEquals(java.util.stream.IntStream.range(rejected + 1, limit).toArray(), iterator.toArray());
                        assertFalse(iterator.hasNext());
                    }
                }
            }
        }

        @Test
        public void wrapsCheckedExceptionAndRejectsInvalidRanges() {
            final RuntimeException ex = assertThrows(RuntimeException.class, () -> Matrices.mapIndicesToInt(2, 2, (i, j) -> {
                if (i == 0 && j == 1) {
                    throw new IOException("boom");
                }
                return i + j;
            }, false).toArray());
            assertInstanceOf(IOException.class, ex.getCause());

            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.mapIndicesToInt(-1, 2, 0, 2, (i, j) -> i + j, false));
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.mapIndicesToInt(3, 1, 0, 2, (i, j) -> i + j, false));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 1", "1, -1" })
        public void rejectsNegativeDimensionsWithExplicitMode(final int rows, final int columns) {
            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndicesToInt(rows, columns, (i, j) -> i + j, false));
        }
    }

    @Nested
    class ForEachCartesianIndicesTests {

        @Test
        public void computesSquareAndRectangularProductsSequentiallyAndInParallel() {
            final IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            final int[][] defaultResult = new int[2][2];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> defaultResult[i][j] += a.get(i, k) * b.get(k, j));
            assertArrayEquals(new int[][] { { 19, 22 }, { 43, 50 } }, defaultResult);

            final int[][] seqResult = new int[2][2];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> seqResult[i][j] += a.get(i, k) * b.get(k, j), false);
            assertArrayEquals(defaultResult, seqResult);

            final int[][] parResult = new int[2][2];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> {
                synchronized (parResult) {
                    parResult[i][j] += a.get(i, k) * b.get(k, j);
                }
            }, true);
            assertArrayEquals(defaultResult, parResult);

            // Smallest dimension is commonDimension (3x2 * 2x4)
            final IntMatrix r1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            final IntMatrix r2 = IntMatrix.wrap(new int[][] { { 7, 8, 9, 10 }, { 11, 12, 13, 14 } });
            final int[][] r12 = new int[3][4];
            Matrices.forEachCartesianIndices(r1, r2, (i, j, k) -> r12[i][j] += r1.get(i, k) * r2.get(k, j), false);
            assertEquals(29, r12[0][0]);
            assertEquals(65, r12[1][0]);

            // Smallest dimension is columnCountB (4x3 * 3x2)
            final IntMatrix c1 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 }, { 10, 11, 12 } });
            final IntMatrix c2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            final int[][] c12 = new int[4][2];
            Matrices.forEachCartesianIndices(c1, c2, (i, j, k) -> c12[i][j] += c1.get(i, k) * c2.get(k, j), false);
            assertEquals(22, c12[0][0]);
            assertEquals(28, c12[0][1]);

            // 1x3 * 3x1 and 3x1 * 1x3
            final IntMatrix row = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            final IntMatrix col = IntMatrix.wrap(new int[][] { { 4 }, { 5 }, { 6 } });
            final int[][] dot = new int[1][1];
            Matrices.forEachCartesianIndices(row, col, (i, j, k) -> dot[i][j] += row.get(i, k) * col.get(k, j));
            assertEquals(32, dot[0][0]);

            final int[][] outer = new int[3][3];
            Matrices.forEachCartesianIndices(IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } }), IntMatrix.wrap(new int[][] { { 4, 5, 6 } }), (i, j, k) -> {
                synchronized (outer) {
                    outer[i][j] += (i + 1) * (j + 4);
                }
            }, true);
            assertArrayEquals(new int[][] { { 4, 5, 6 }, { 8, 10, 12 }, { 12, 15, 18 } }, outer);
        }

        @ParameterizedTest
        @CsvSource({ "1, 2, 3", "1, 3, 2", "2, 1, 3", "3, 1, 2", "2, 3, 1", "3, 2, 1", "0, 2, 3", "2, 0, 3", "2, 3, 0" })
        public void everyDimensionOrderingVisitsEachTriple(final int rows, final int common, final int columns) {
            final var left = IntMatrix.empty().resize(rows, common);
            final var right = IntMatrix.empty().resize(common, columns);
            final Set<String> expected = new HashSet<>();
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < columns; j++) {
                    for (int k = 0; k < common; k++) {
                        expected.add(i + "," + j + "," + k);
                    }
                }
            }
            for (final boolean parallel : new boolean[] { false, true }) {
                final var actual = ConcurrentHashMap.<String> newKeySet();
                Matrices.forEachCartesianIndices(left, right, (i, j, k) -> assertTrue(actual.add(i + "," + j + "," + k)), parallel);
                assertEquals(expected, actual);
            }
        }

        @Test
        public void productLoopsPreserveSequentialDimensionOrderAndAscendingKPerOutputCell() {
            for (int rows = 1; rows <= 3; rows++) {
                for (int common = 1; common <= 3; common++) {
                    for (int columns = 1; columns <= 3; columns++) {
                        checkProduct(rows, common, columns);
                    }
                }
            }
            checkProduct(2, 2051, 3);
            checkProduct(3, 2, 2051);
            checkProduct(2051, 3, 2);
        }

        private static void checkProduct(final int rows, final int common, final int columns) {
            final IntMatrix a = IntMatrix.wrap(new int[rows][common]);
            final IntMatrix b = IntMatrix.wrap(new int[common][columns]);
            final List<List<Integer>> actual = new ArrayList<>();
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> actual.add(List.of(i, k, j)), false);

            // Stable sort gives the tie order i, k, j. Build the expected sequence independently.
            final int[] sizes = { rows, common, columns };
            final List<Integer> order = new ArrayList<>(List.of(0, 1, 2));
            order.sort(Comparator.comparingInt(axis -> sizes[axis]));
            final List<List<Integer>> expected = new ArrayList<>();
            final int[] index = new int[3];
            for (int p = 0; p < rows * common * columns; p++) {
                int rest = p;
                for (int axis = 2; axis >= 0; axis--) {
                    final int d = order.get(axis);
                    index[d] = rest % sizes[d];
                    rest /= sizes[d];
                }
                expected.add(List.of(index[0], index[1], index[2]));
            }
            assertEquals(expected, actual);

            final AtomicIntegerArray counts = new AtomicIntegerArray(rows * columns);
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> assertEquals(k, counts.getAndIncrement(i * columns + j)), true);
            for (int p = 0; p < counts.length(); p++) {
                assertEquals(common, counts.get(p));
            }
        }

        @Test
        public void parallelCartesianTraversalWithZeroWorkReturnsImmediately() {
            final IntMatrix left = IntMatrix.wrap(new int[64][0]);
            final IntMatrix right = IntMatrix.empty();
            final AtomicInteger invocationCount = new AtomicInteger();

            assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> Matrices.forEachCartesianIndices(left, right, (i, j, k) -> invocationCount.incrementAndGet(), true));
            assertEquals(0, invocationCount.get());
        }

        @Test
        public void rejectsIncompatibleDimensionsAndNullArguments() {
            final IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final IntMatrix incompatible = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });

            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, incompatible, (i, j, k) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, incompatible, (i, j, k) -> {
            }, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(null, b, (i, j, k) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, null, (i, j, k) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, b, (Throwables.IntTriConsumer<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(null, b, (i, j, k) -> {
            }, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, null, (i, j, k) -> {
            }, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.forEachCartesianIndices(a, b, (Throwables.IntTriConsumer<RuntimeException>) null, false));
        }

        @Test
        public void crossTypeCartesianTraversalMatchesAcrossSequentialParallelAndForceOnModes() {
            final IntMatrix left = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final DoubleMatrix right = DoubleMatrix.wrap(new double[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            final AtomicInteger seqCartesian = new AtomicInteger();
            final AtomicInteger parCartesian = new AtomicInteger();
            Matrices.forEachCartesianIndices(left, right, (i, j, k) -> seqCartesian.addAndGet((i + 1) * 100 + (j + 1) * 10 + (k + 1)), false);
            Matrices.forEachCartesianIndices(left, right, (i, j, k) -> parCartesian.addAndGet((i + 1) * 100 + (j + 1) * 10 + (k + 1)), true);
            assertEquals(seqCartesian.get(), parCartesian.get());
            assertEquals(seqCartesian.get(), Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> {
                final AtomicInteger auto = new AtomicInteger();
                Matrices.forEachCartesianIndices(left, right, (i, j, k) -> auto.addAndGet((i + 1) * 100 + (j + 1) * 10 + (k + 1)));
                return auto.get();
            }));
        }
    }

    @Nested
    class StackVerticallyTests {

        @Test
        public void manyMatricesPreservesOrder() {
            final List<IntMatrix> matrices = List.of(IntMatrix.wrap(new int[][] { { 1, 2 } }), IntMatrix.wrap(new int[][] { { 3, 4 } }),
                    IntMatrix.wrap(new int[][] { { 5, 6 } }), IntMatrix.wrap(new int[][] { { 7, 8 } }), IntMatrix.wrap(new int[][] { { 9, 10 } }));

            final IntMatrix result = Matrices.stackVertically(matrices);

            assertArrayEquals(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 }, { 7, 8 }, { 9, 10 } }, result.unsafeBackingArray());
        }

        @Test
        public void preservesRuntimeDimensionForArrayValuedElements() {
            final Matrix<Object[]> strings = Matrix.wrap((Object[][][]) new String[][][] { { { "a" } } });
            final Matrix<Object[]> integers = Matrix.wrap((Object[][][]) new Integer[][][] { { { 1 } } });
            final Matrix<Object[]> longs = Matrix.wrap((Object[][][]) new Long[][][] { { { 2L } } });

            final Matrix<Object[]> stacked = Matrices.stackVertically(List.of(strings, integers, longs));

            assertArrayEquals(new Object[] { "a" }, stacked.rowCopy(0)[0]);
            assertArrayEquals(new Object[] { 1 }, stacked.rowCopy(1)[0]);
            assertArrayEquals(new Object[] { 2L }, stacked.rowCopy(2)[0]);
            assertTrue(stacked.elementType().isArray());
        }

        @Test
        public void repeatedAndSingletonSharedEmptiesRemainRuntimeTypeNeutralOrReturnSharedInstance() {
            final Matrix<String> empty = Matrix.empty(String.class);
            final Matrix<String> typedEmpty = Matrix.wrap(new String[0][0]);

            final Matrix<String> vertical = Matrices.stackVertically(List.of(empty, empty, typedEmpty)).resize(1, 1);
            final Matrix<String> horizontal = Matrices.stackHorizontally(List.of(empty, empty, typedEmpty)).resize(1, 1);
            assertEquals(String.class, vertical.rowView(0).getClass().getComponentType());
            assertEquals(String.class, horizontal.rowView(0).getClass().getComponentType());

            final Matrix<String> verticalOnly = Matrices.stackVertically(List.of(Matrix.empty(String.class)));
            final Matrix<String> horizontalOnly = Matrices.stackHorizontally(List.of(Matrix.empty(String.class)));
            assertEquals(String.class, verticalOnly.stackVertically(typedEmpty).resize(1, 1).rowView(0).getClass().getComponentType());
            assertEquals(String.class, horizontalOnly.stackHorizontally(typedEmpty).resize(1, 1).rowView(0).getClass().getComponentType());

            assertEquals(Matrix.empty(), Matrices.stackVertically(List.of(Matrix.empty(), Matrix.empty())));
            assertEquals(Matrix.empty(), Matrices.stackHorizontally(List.of(Matrix.empty(), Matrix.empty())));

            final Matrix<Object> shared = Matrix.empty();
            assertSame(shared, Matrices.stackVertically(List.of(shared)));
            final Matrix<Integer> typed = Matrix.empty(Integer.class);
            final Matrix<Integer> singletonTyped = Matrices.stackVertically(List.of(typed));
            assertEquals(typed, singletonTyped);
            assertNotSame(typed, singletonTyped);
        }

        @Test
        public void allMatrixTypesCopyValuesAndStorageIndependently() {
            final var bool1 = BooleanMatrix.wrap(new boolean[][] { { true, true } });
            final var bool2 = BooleanMatrix.wrap(new boolean[][] { { false, true } });
            final var boolStacked = Matrices.stackVertically(List.of(bool1, bool2));
            bool1.set(0, 0, false);
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true }, { false, true } }), boolStacked);

            final var byte1 = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 } });
            final var byte2 = ByteMatrix.wrap(new byte[][] { { (byte) 3, (byte) 4 } });
            final var byteStacked = Matrices.stackVertically(List.of(byte1, byte2));
            byte1.set(0, 0, (byte) 0);
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } }), byteStacked);

            final var char1 = CharMatrix.wrap(new char[][] { { (char) 1, (char) 2 } });
            final var char2 = CharMatrix.wrap(new char[][] { { (char) 3, (char) 4 } });
            final var charStacked = Matrices.stackVertically(List.of(char1, char2));
            char1.set(0, 0, (char) 0);
            assertEquals(CharMatrix.wrap(new char[][] { { (char) 1, (char) 2 }, { (char) 3, (char) 4 } }), charStacked);

            final var short1 = ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2 } });
            final var short2 = ShortMatrix.wrap(new short[][] { { (short) 3, (short) 4 } });
            final var shortStacked = Matrices.stackVertically(List.of(short1, short2));
            short1.set(0, 0, (short) 0);
            assertEquals(ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2 }, { (short) 3, (short) 4 } }), shortStacked);

            final var int1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var int2 = IntMatrix.wrap(new int[][] { { 3, 4 } });
            final var intStacked = Matrices.stackVertically(List.of(int1, int2));
            int1.set(0, 0, 0);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), intStacked);

            final var long1 = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            final var long2 = LongMatrix.wrap(new long[][] { { 3L, 4L } });
            final var longStacked = Matrices.stackVertically(List.of(long1, long2));
            long1.set(0, 0, 0L);
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), longStacked);

            final var float1 = FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f } });
            final var float2 = FloatMatrix.wrap(new float[][] { { 3.0f, 4.0f } });
            final var floatStacked = Matrices.stackVertically(List.of(float1, float2));
            float1.set(0, 0, 0.0f);
            assertEquals(FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f }, { 3.0f, 4.0f } }), floatStacked);

            final var double1 = DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d } });
            final var double2 = DoubleMatrix.wrap(new double[][] { { 3.0d, 4.0d } });
            final var doubleStacked = Matrices.stackVertically(List.of(double1, double2));
            double1.set(0, 0, 0.0d);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d }, { 3.0d, 4.0d } }), doubleStacked);

            final var obj1 = Matrix.wrap(new Integer[][] { { 1, 2 } });
            final var obj2 = Matrix.wrap(new Integer[][] { { 3, 4 } });
            final var objStacked = Matrices.stackVertically(List.of(obj1, obj2));
            obj1.set(0, 0, 0);
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } }), objStacked);
        }

        @Test
        public void allocatesIndependentRowsAndPreservesZeroByNShapesAndSingletonCopy() {
            final IntMatrix first = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final IntMatrix second = IntMatrix.wrap(new int[][] { { 3, 4 } });
            final IntMatrix vertical = Matrices.stackVertically(List.of(first, second));
            first.set(0, 0, 99);
            vertical.set(1, 0, 88);
            assertArrayEquals(new int[] { 1, 2 }, vertical.rowCopy(0));
            assertArrayEquals(new int[] { 3, 4 }, second.rowCopy(0));

            final IntMatrix zeroByThree = IntMatrix.empty().resize(0, 3);
            assertShape(Matrices.stackVertically(List.of(zeroByThree, zeroByThree)), 0, 3);
            assertShape(Matrices.stackHorizontally(List.of(IntMatrix.empty().resize(0, 2), zeroByThree)), 0, 5);

            final var original = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var stacked = Matrices.stackVertically(List.of(original));
            assertEquals(original, stacked);
            assertNotSame(original, stacked);
            original.set(0, 0, 99);
            assertEquals(1, stacked.get(0, 0));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void naryStackOfIncompatibleStorageEitherRejectsMixedClassesOrResolvesTheGenericElementType() {
            final Matrix<Integer> ints = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            final Matrix<Long> longs = Matrix.wrap(Long.class, new Long[][] { { 3L, 4L } });
            final IntMatrix primitive = IntMatrix.wrap(new int[][] { { 5, 6 } });

            final IllegalArgumentException mixed = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.stackVertically((List) Arrays.asList(ints, longs, primitive)));
            assertEquals(
                    "Cannot stack matrices of different types: matrices[0] is " + Matrix.class.getName() + " but matrices[2] is " + IntMatrix.class.getName(),
                    mixed.getMessage());
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally((List) Arrays.asList(primitive, ints)));

            // Dimension errors still come first.
            final IntMatrix wide = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically((List) Arrays.asList(ints, wide))).getMessage()
                    .startsWith("Column count mismatch"));

            final Matrix<Number> vertical = (Matrix) Matrices.stackVertically((List) Arrays.asList(ints, longs));
            assertEquals(2, vertical.rowCount());
            assertEquals(Integer.valueOf(1), vertical.get(0, 0));
            assertEquals(Long.valueOf(4L), vertical.get(1, 1));
            assertTrue(Number.class.isAssignableFrom(vertical.elementType()), vertical.elementType().getName());

            final Matrix<Number> horizontal = (Matrix) Matrices.stackHorizontally((List) Arrays.asList(ints, longs, ints));
            assertEquals(6, horizontal.columnCount());
            assertEquals(Long.valueOf(3L), horizontal.get(0, 2));
            assertSame(vertical.elementType(), horizontal.elementType());
        }

        @Test
        public void primitiveStacksSkipRepeatedEmptyColumnsAndOwnDistinctZeroWidthRows() {
            final IntMatrix empty = IntMatrix.wrap(new int[10][0]);
            final IntMatrix nonEmpty = IntMatrix.wrap(new int[10][1]);
            nonEmpty.set(9, 0, 42);
            final IntMatrix result = Matrices.stackHorizontally(List.of(empty, nonEmpty, empty, nonEmpty, empty));
            assertArrayEquals(new int[] { 42, 42 }, result.rowView(9));
            result.set(9, 0, 0);
            assertEquals(42, nonEmpty.get(9, 0));
            assertEquals(42, result.get(9, 1));

            final IntMatrix vertical = Matrices.stackVertically(List.of(empty, empty));
            assertEquals(20, vertical.rowCount());
            assertEquals(0, vertical.columnCount());
            assertNotSame(empty.rowView(0), vertical.rowView(0));
            assertNotSame(vertical.rowView(0), vertical.rowView(10));
        }

        @Test
        public void anInferredStackTypeCanRejectAValueThatTheStaticTypeAllows() {
            final Number[][] integers = new Integer[][] { { 1 } };
            final List<Matrix<Number>> inputs = List.of(Matrix.wrap(integers), Matrix.wrap(integers));

            for (final Matrix<Number> inferred : List.of(Matrices.stackVertically(inputs), Matrices.stackHorizontally(inputs))) {
                assertEquals(Integer.class, inferred.elementType());
                assertThrows(ArrayStoreException.class, () -> inferred.set(0, 0, 2.5d));
            }

            for (final Matrix<Number> typed : List.of(Matrices.stackVertically(inputs, Number.class), Matrices.stackHorizontally(inputs, Number.class))) {
                assertEquals(Number.class, typed.elementType());
                typed.set(0, 0, 2.5d);
                assertEquals(2.5d, typed.get(0, 0));
            }
        }

        @Test
        public void rejectsNonAdjacentShapeMismatchMixedStorageOverflowNullElementsAndCumulativeRowOverflow() {
            final IntMatrix row1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final IntMatrix row2 = IntMatrix.wrap(new int[][] { { 3, 4 } });
            final IntMatrix badColumns = IntMatrix.wrap(new int[][] { { 5, 6, 7 } });
            final IntMatrix row3 = IntMatrix.wrap(new int[][] { { 8, 9 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(row1, row2, badColumns, row3)));

            final IntMatrix column1 = IntMatrix.wrap(new int[][] { { 1 }, { 2 } });
            final IntMatrix column2 = IntMatrix.wrap(new int[][] { { 3 }, { 4 } });
            final IntMatrix badRows = IntMatrix.wrap(new int[][] { { 5 } });
            final IntMatrix column3 = IntMatrix.wrap(new int[][] { { 6 }, { 7 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(column1, column2, badRows, column3)));

            final Matrix<Number> first = Matrix.wrap(new Integer[][] { { 1 } });
            final Matrix<Number> second = Matrix.wrap(new Double[][] { { 2.0 } });
            final Matrix<Number> badObjColumns = Matrix.wrap(new Long[][] { { 3L, 4L } });
            final Matrix<Number> badObjRows = Matrix.wrap(new Float[][] { { 3f }, { 4f } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(first, second, badObjColumns)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(first, second, badObjRows)));

            final Matrix<Object> almostFull = Matrix.wrap((Object[][]) new String[0][0]).resize(0, Integer.MAX_VALUE - 1);
            final Matrix<Object> oneMore = Matrix.wrap((Object[][]) new Integer[0][0]).resize(0, 1);
            final Matrix<Object> overflowing = Matrix.wrap((Object[][]) new Long[0][0]).resize(0, 1);
            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.stackHorizontally(List.of(almostFull, oneMore, overflowing)));
            assertEquals("Merged column count overflow: 2147483647 + 1 = 2147483648 exceeds Integer.MAX_VALUE", failure.getMessage());

            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList((IntMatrix) null)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList((IntMatrix) null, intMatrix1)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList(intMatrix1, (IntMatrix) null)));

            final var tallZeroWidth = IntMatrix.wrap(new int[65_536][0]);
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.nCopies(32_768, tallZeroWidth)));

            final Matrix<Number> tallMixed = Matrix.<Number> wrap(new Integer[65_536][0]);
            final List<Matrix<Number>> matrices = new ArrayList<>(Collections.nCopies(32_769, tallMixed));
            matrices.set(1, Matrix.<Number> wrap(new Long[1][0]));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(matrices));
        }

        @Test
        public void matrixStackNullTargetElementTypeReportsTargetElementType() {
            final Matrix<String> a = Matrix.wrap(String.class, new String[][] { { "a" } });
            final Matrix<String> b = Matrix.wrap(String.class, new String[][] { { "b" } });

            final IllegalArgumentException vEx = assertThrows(IllegalArgumentException.class, () -> a.stackVertically(b, null));
            assertTrue(vEx.getMessage().contains("'" + cs.targetElementType + "'"), vEx.getMessage());

            final IllegalArgumentException hEx = assertThrows(IllegalArgumentException.class, () -> a.stackHorizontally(b, null));
            assertTrue(hEx.getMessage().contains("'" + cs.targetElementType + "'"), hEx.getMessage());
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void rawMixedTypeNaryStackThrowsIllegalArgumentException() {
            final List mixed = List.of(IntMatrix.wrap(new int[][] { { 1 } }), LongMatrix.wrap(new long[][] { { 2L } }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(mixed));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(mixed));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void naryStackingDiagnosticsSingleNonEmptyHorizontalFastPathAndPrimitiveAllocateRows() {
            // N-ary stacking diagnostic names matrices[0] and matrices[2]; null element still takes precedence.
            final Matrix<Integer> m2x2 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2x3 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals("Column count mismatch for stackVertically: matrices[0] has 2 columns but matrices[2] has 3",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(m2x2, m2x2, m2x3), Number.class)).getMessage());
            assertEquals("matrices[3] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList(m2x2, m2x2, m2x3, null), Number.class))
                            .getMessage());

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

            // Covariant String[] rows widened specifically to Object[] in copyStackedRows count == 1.
            final Matrix<Object> covStrings2x2 = new Matrix<>(new Object[][] { new String[] { "x", "y" }, new String[] { "z", "w" } });
            final Matrix<Object> hCount1ObjWidened = Matrices.stackHorizontally(List.of(objEmpty2x0, covStrings2x2), Object.class);
            assertEquals(Object[].class, hCount1ObjWidened.rowView(0).getClass());
            hCount1ObjWidened.set(0, 0, 123);
            assertEquals(123, hCount1ObjWidened.get(0, 0));
            assertEquals("x", covStrings2x2.get(0, 0));

            // Non-reflective primitive allocateRows stacking for all 8 primitive matrix types.
            assertEquals(2,
                    Matrices.stackVertically(List.of(BooleanMatrix.wrap(new boolean[][] { { true } }), BooleanMatrix.wrap(new boolean[][] { { false } })))
                            .rowCount());
            assertEquals(2,
                    Matrices.stackHorizontally(List.of(BooleanMatrix.wrap(new boolean[][] { { true } }), BooleanMatrix.wrap(new boolean[][] { { false } })))
                            .columnCount());
            assertEquals(2, Matrices.stackVertically(List.of(ByteMatrix.wrap(new byte[][] { { 1 } }), ByteMatrix.wrap(new byte[][] { { 2 } }))).rowCount());
            assertEquals(2,
                    Matrices.stackHorizontally(List.of(ByteMatrix.wrap(new byte[][] { { 1 } }), ByteMatrix.wrap(new byte[][] { { 2 } }))).columnCount());
            assertEquals(2, Matrices.stackVertically(List.of(CharMatrix.wrap(new char[][] { { 'a' } }), CharMatrix.wrap(new char[][] { { 'b' } }))).rowCount());
            assertEquals(2,
                    Matrices.stackHorizontally(List.of(CharMatrix.wrap(new char[][] { { 'a' } }), CharMatrix.wrap(new char[][] { { 'b' } }))).columnCount());
            assertEquals(2, Matrices.stackVertically(List.of(ShortMatrix.wrap(new short[][] { { 1 } }), ShortMatrix.wrap(new short[][] { { 2 } }))).rowCount());
            assertEquals(2,
                    Matrices.stackHorizontally(List.of(ShortMatrix.wrap(new short[][] { { 1 } }), ShortMatrix.wrap(new short[][] { { 2 } }))).columnCount());
            assertEquals(2, Matrices.stackVertically(List.of(IntMatrix.wrap(new int[][] { { 1 } }), IntMatrix.wrap(new int[][] { { 2 } }))).rowCount());
            assertEquals(2, Matrices.stackHorizontally(List.of(IntMatrix.wrap(new int[][] { { 1 } }), IntMatrix.wrap(new int[][] { { 2 } }))).columnCount());
            assertEquals(2, Matrices.stackVertically(List.of(LongMatrix.wrap(new long[][] { { 1L } }), LongMatrix.wrap(new long[][] { { 2L } }))).rowCount());
            assertEquals(2,
                    Matrices.stackHorizontally(List.of(LongMatrix.wrap(new long[][] { { 1L } }), LongMatrix.wrap(new long[][] { { 2L } }))).columnCount());
            assertEquals(2,
                    Matrices.stackVertically(List.of(FloatMatrix.wrap(new float[][] { { 1f } }), FloatMatrix.wrap(new float[][] { { 2f } }))).rowCount());
            assertEquals(2,
                    Matrices.stackHorizontally(List.of(FloatMatrix.wrap(new float[][] { { 1f } }), FloatMatrix.wrap(new float[][] { { 2f } }))).columnCount());
            assertEquals(2,
                    Matrices.stackVertically(List.of(DoubleMatrix.wrap(new double[][] { { 1d } }), DoubleMatrix.wrap(new double[][] { { 2d } }))).rowCount());
            assertEquals(2, Matrices.stackHorizontally(List.of(DoubleMatrix.wrap(new double[][] { { 1d } }), DoubleMatrix.wrap(new double[][] { { 2d } })))
                    .columnCount());
        }
    }

    @Nested
    class StackHorizontallyTests {

        @Test
        public void manyMatricesPreservesOrder() {
            final List<IntMatrix> matrices = List.of(IntMatrix.wrap(new int[][] { { 1 }, { 2 } }), IntMatrix.wrap(new int[][] { { 3 }, { 4 } }),
                    IntMatrix.wrap(new int[][] { { 5 }, { 6 } }), IntMatrix.wrap(new int[][] { { 7 }, { 8 } }), IntMatrix.wrap(new int[][] { { 9 }, { 10 } }));

            final IntMatrix result = Matrices.stackHorizontally(matrices);

            assertArrayEquals(new int[][] { { 1, 3, 5, 7, 9 }, { 2, 4, 6, 8, 10 } }, result.unsafeBackingArray());
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void heterogeneousObjectStorageRetainsCompatibility() {
            final Matrix<Number> broad1 = Matrix.wrap(new Number[][] { { 1 } });
            final Matrix<Number> broad2 = Matrix.wrap(new Number[][] { { 2L } });
            final Matrix<Number> narrowInteger = (Matrix) Matrix.wrap(new Integer[][] { { 3 } });
            final Matrix<Number> narrowDouble = (Matrix) Matrix.wrap(new Double[][] { { 4.5 } });

            final Matrix<Number> result = Matrices.stackHorizontally(List.of(broad1, broad2, narrowInteger, narrowDouble));

            assertArrayEquals(new Number[] { 1, 2L, 3, 4.5 }, result.rowCopy(0));
            assertEquals(Number.class, result.elementType());
        }

        @Test
        public void allMatrixTypesCopyValuesAndStorageIndependently() {
            final var bool1 = BooleanMatrix.wrap(new boolean[][] { { true, true } });
            final var bool2 = BooleanMatrix.wrap(new boolean[][] { { false, true } });
            final var boolStacked = Matrices.stackHorizontally(List.of(bool1, bool2));
            bool1.set(0, 0, false);
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true, false, true } }), boolStacked);

            final var byte1 = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 } });
            final var byte2 = ByteMatrix.wrap(new byte[][] { { (byte) 3, (byte) 4 } });
            final var byteStacked = Matrices.stackHorizontally(List.of(byte1, byte2));
            byte1.set(0, 0, (byte) 0);
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2, (byte) 3, (byte) 4 } }), byteStacked);

            final var char1 = CharMatrix.wrap(new char[][] { { (char) 1, (char) 2 } });
            final var char2 = CharMatrix.wrap(new char[][] { { (char) 3, (char) 4 } });
            final var charStacked = Matrices.stackHorizontally(List.of(char1, char2));
            char1.set(0, 0, (char) 0);
            assertEquals(CharMatrix.wrap(new char[][] { { (char) 1, (char) 2, (char) 3, (char) 4 } }), charStacked);

            final var short1 = ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2 } });
            final var short2 = ShortMatrix.wrap(new short[][] { { (short) 3, (short) 4 } });
            final var shortStacked = Matrices.stackHorizontally(List.of(short1, short2));
            short1.set(0, 0, (short) 0);
            assertEquals(ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2, (short) 3, (short) 4 } }), shortStacked);

            final var int1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var int2 = IntMatrix.wrap(new int[][] { { 3, 4 } });
            final var intStacked = Matrices.stackHorizontally(List.of(int1, int2));
            int1.set(0, 0, 0);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } }), intStacked);

            final var long1 = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            final var long2 = LongMatrix.wrap(new long[][] { { 3L, 4L } });
            final var longStacked = Matrices.stackHorizontally(List.of(long1, long2));
            long1.set(0, 0, 0L);
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L, 4L } }), longStacked);

            final var float1 = FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f } });
            final var float2 = FloatMatrix.wrap(new float[][] { { 3.0f, 4.0f } });
            final var floatStacked = Matrices.stackHorizontally(List.of(float1, float2));
            float1.set(0, 0, 0.0f);
            assertEquals(FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f, 3.0f, 4.0f } }), floatStacked);

            final var double1 = DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d } });
            final var double2 = DoubleMatrix.wrap(new double[][] { { 3.0d, 4.0d } });
            final var doubleStacked = Matrices.stackHorizontally(List.of(double1, double2));
            double1.set(0, 0, 0.0d);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d, 3.0d, 4.0d } }), doubleStacked);

            final var obj1 = Matrix.wrap(new Integer[][] { { 1, 2 } });
            final var obj2 = Matrix.wrap(new Integer[][] { { 3, 4 } });
            final var objStacked = Matrices.stackHorizontally(List.of(obj1, obj2));
            obj1.set(0, 0, 0);
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2, 3, 4 } }), objStacked);
        }

        @Test
        @SuppressWarnings("deprecation")
        public void skipsZeroWidthInputsOnlyAfterTypeResolutionAndLeavesTheCollectionIntact() {
            final Matrix<Number> empty = Matrix.wrap(Number.class, new Number[10][0]);
            // Only the empty input contributes the wider type to the inferred stack.
            final Matrix<Number> a = new Matrix<>(new Integer[10][1]);
            final Matrix<Number> b = new Matrix<>(new Integer[10][2]);
            a.set(9, 0, 11);
            b.set(9, 0, 22);
            b.set(9, 1, 33);
            final List<Matrix<Number>> inputs = Arrays.asList(empty, a, empty, b, empty, a, empty);

            for (final Matrix<Number> result : List.of(Matrices.stackHorizontally(inputs), Matrices.stackHorizontally(inputs, Number.class))) {
                assertSame(Number.class, result.elementType());
                assertArrayEquals(new Number[] { 11, 22, 33, 11 }, result.rowView(9));
                result.set(9, 0, 1.25);
                assertEquals(11, a.get(9, 0));
                assertEquals(11, result.get(9, 3));
                assertNotSame(result.rowView(8), result.rowView(9));
            }

            assertSame(empty, inputs.get(0));
            assertSame(a, inputs.get(1));
            assertSame(b, inputs.get(3));
            assertTrue(assertThrows(IllegalArgumentException.class,
                    () -> Matrices.stackHorizontally(List.of(a, Matrix.wrap(Number.class, new Number[9][0])), Number.class)).getMessage()
                            .contains("Row count mismatch"));
        }

        @Test
        public void singlePrimitiveCopiesStorageAndNullOrOverflowingInputsThrow() {
            final var original = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var stacked = Matrices.stackHorizontally(List.of(original));
            assertEquals(original, stacked);
            assertNotSame(original, stacked);
            original.set(0, 0, 99);
            assertEquals(1, stacked.get(0, 0));

            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Arrays.asList((IntMatrix) null)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Arrays.asList((IntMatrix) null, intMatrix1)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Arrays.asList(intMatrix1, (IntMatrix) null)));

            final var wide = IntMatrix.empty().resize(0, Integer.MAX_VALUE);
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(wide, wide)));
        }
    }

    @Nested
    class ZipArrayBlocksTests {

        // With 2^19 inputs the 8 MiB budget allows 16 byte[], 4 int[] or 2 double[] buffers.
        // Give each zip one more cell than its limit so an uncapped dispatcher would exceed it.
        private static final int BUDGET_INPUTS = 1 << 19;

        private static void checkSharedBuffers(final int tasks, final Object expected, final Function<Set<Object>, ?> zip) {
            // One buffer per scheduled block, even when the same worker runs multiple blocks.
            final Set<Object> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
            assertEquals(expected, Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> zip.apply(buffers)));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED ? tasks : 1, buffers.size());
        }

        @Test
        public void byteInputsKeepTheirFullTaskBudgetForWiderResults() {
            final var bytes = Collections.nCopies(BUDGET_INPUTS, ByteMatrix.range((byte) 0, (byte) 17));
            final IntMatrix expected = IntMatrix.range(0, 17);

            checkSharedBuffers(16, expected, buffers -> Matrices.zipToInt(bytes, values -> {
                buffers.add(values);
                return (int) values[BUDGET_INPUTS - 1];
            }, true));
            checkSharedBuffers(16, expected.boxed(), buffers -> Matrices.zipToObj(bytes, values -> {
                buffers.add(values);
                return (int) values[BUDGET_INPUTS - 1];
            }, true, Integer.class));
        }

        @Test
        public void intInputsUseTheSameTaskBudgetForAllResultTypes() {
            final IntMatrix data = IntMatrix.range(0, 5);
            final var ints = Collections.nCopies(BUDGET_INPUTS, data);

            checkSharedBuffers(4, data.toLongMatrix(), buffers -> Matrices.zipToLong(ints, values -> {
                buffers.add(values);
                return (long) values[BUDGET_INPUTS - 1];
            }, true));
            checkSharedBuffers(4, data.toDoubleMatrix(), buffers -> Matrices.zipToDouble(ints, values -> {
                buffers.add(values);
                return (double) values[BUDGET_INPUTS - 1];
            }, true));
            checkSharedBuffers(4, data.boxed(), buffers -> Matrices.zipToObj(ints, values -> {
                buffers.add(values);
                return values[BUDGET_INPUTS - 1];
            }, true, Integer.class));
        }

        @Test
        public void doubleInputsLimitTasksEvenForSmallerResultCells() {
            final DoubleMatrix data = DoubleMatrix.wrap(new double[] { 0, 1, 2 });
            final var doubles = Collections.nCopies(BUDGET_INPUTS, data);

            checkSharedBuffers(2, data.boxed(), buffers -> Matrices.zipToObj(doubles, values -> {
                buffers.add(values);
                return values[BUDGET_INPUTS - 1];
            }, true, Double.class));
        }

        @Test
        public void arrayZipCreatesASharedTableOnlyWhenTwoTasksFit() {
            // Exactly two long[] buffers fit at the boundary. One more input forces a single task.
            final LongMatrix first = LongMatrix.newBlankResult(3, 4);
            final AtomicInteger tables = new AtomicInteger();
            final double[][] shared = new double[3][];
            final double[][] local = new double[3][];
            for (final int inputs : new int[] { BUDGET_INPUTS, BUDGET_INPUTS + 1 }) {
                final double[][] result = Matrices.zipArrayBlocks(first, Double.BYTES, inputs, rows -> {
                    assertEquals(first.rowCount(), rows);
                    tables.incrementAndGet();
                    return shared;
                }, (table, r0, r1, c0, c1, traversal, batch) -> {
                    if (inputs == BUDGET_INPUTS) {
                        assertSame(shared, table);
                        return table;
                    }
                    assertNull(table);
                    assertEquals(0, r0);
                    assertEquals(first.rowCount(), r1);
                    assertEquals(0, c0);
                    assertEquals(first.columnCount(), c1);
                    return local;
                });
                assertSame(inputs == BUDGET_INPUTS ? shared : local, result);
                assertEquals(1, tables.get());
            }
        }

        @Test
        public void cancellationBatchingUsesTheReducedTaskLimit() {
            // At 32,768 long inputs the budget permits 32 tasks. Sixteen cells are exactly
            // at the polling threshold. A seventeenth exceeds it only with the reduced limit.
            final int inputs = 1 << 15;
            final AtomicInteger cells = new AtomicInteger();
            final double[][] shared = new double[1][];
            final var result = Matrices.zipArrayBlocks(LongMatrix.range(0, 16), Double.BYTES, inputs, rows -> shared,
                    (table, r0, r1, c0, c1, traversal, batch) -> {
                        assertSame(shared, table);
                        assertNull(traversal);
                        assertEquals(0, batch);
                        cells.addAndGet((r1 - r0) * (c1 - c0));
                        return table;
                    });
            assertSame(shared, result);
            assertEquals(16, cells.get());

            final var failed = new AtomicReference<Matrices.ParallelIndexTraversal>();
            final IllegalStateException failure = new IllegalStateException("stop");
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> Matrices.zipArrayBlocks(LongMatrix.range(0, 17), Double.BYTES, inputs, rows -> shared, (table, r0, r1, c0, c1, traversal, batch) -> {
                        assertSame(shared, table);
                        assertNotNull(traversal);
                        assertEquals(1, batch);
                        if (failed.compareAndSet(null, traversal)) {
                            throw failure;
                        }
                        assertSame(failed.get(), traversal);
                        return table;
                    })));

            // Check the next batch explicitly so the test is independent of worker scheduling.
            failed.get().visitCallbackBlock(0, 1, 0, 1, 1, (r0, r1, c0, c1) -> fail("Started another batch after zip failure"));
        }

        @Test
        public void wideInputArraysLimitParallelTasksWithoutLosingCells() {
            final int inputs = 1 << 17;
            final LongMatrix matrix = LongMatrix.range(0, 24).reshape(3, 8);
            final Set<long[]> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

            final DoubleMatrix result = Matrices.callWithParallelMode(ParallelMode.FORCE_ON,
                    () -> Matrices.zipToDouble(Collections.nCopies(inputs, matrix), values -> {
                        buffers.add(values);
                        assertEquals(inputs, values.length);
                        assertEquals(values[0], values[inputs - 1]);
                        values[0] = -1;
                        return (double) values[inputs - 1];
                    }, true));

            assertEquals(matrix.toDoubleMatrix(), result);
            assertTrue(buffers.size() <= 8, () -> "Allocated " + buffers.size() + " buffers of 1 MiB each");
        }

        @Test
        public void longInputWidthSetsTheBudgetEvenWhenTheOutputUsesSmallerCells() {
            // Two long[] buffers would exceed the budget. Sizing them as result references would allow three.
            final int inputs = (1 << 19) + 1;
            final LongMatrix matrix = LongMatrix.wrap(new long[] { 1, 2 }, new long[] { 3, 4 });
            final Set<long[]> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

            final Matrix<Integer> result = Matrices.callWithParallelMode(ParallelMode.FORCE_ON,
                    () -> Matrices.zipToObj(Collections.nCopies(inputs, matrix), values -> {
                        buffers.add(values);
                        return Math.toIntExact(values[inputs - 1]);
                    }, true, Integer.class));

            assertEquals(1, buffers.size());
            assertEquals(Matrix.wrap(Integer.class, new Integer[] { 1, 2 }, new Integer[] { 3, 4 }), result);
        }

        @Test
        public void oneVeryLargeBufferStillAllowsProgressAndUnsharedInputsStayIndependent() {
            final int inputs = (1 << 19) + 1;
            final Matrix<String> data = Matrix.wrap(String.class, new String[] { "a", "b" });
            final var matrices = Collections.nCopies(inputs, data);

            final Set<String[]> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
            final Matrix<String> shared = Matrices.callWithParallelMode(ParallelMode.AUTO, () -> Matrices.zip(matrices, values -> {
                buffers.add(values);
                return values[0] + values[inputs - 1];
            }, true, String.class, String.class));
            assertEquals(1, buffers.size());
            assertArrayEquals(new String[] { "aa", "bb" }, shared.rowView(0));

            final Matrix<String[]> separate = Matrices.callWithParallelMode(ParallelMode.FORCE_ON,
                    () -> Matrices.zip(matrices, values -> values, false, String.class, String[].class));
            assertNotSame(separate.get(0, 0), separate.get(0, 1));
            assertEquals("a", separate.get(0, 0)[inputs - 1]);
            assertEquals("b", separate.get(0, 1)[inputs - 1]);
        }

        @Test
        public void autoChoosesCallbackArrayOwnershipUsingTheWholeFoldCost() {
            final int threshold = Matrices.MIN_COUNT_FOR_PARALLEL / 2;
            final IntMatrix row = IntMatrix.wrap(new int[][] { { 0, 1 } });
            for (final int count : new int[] { threshold - 1, threshold }) {
                final int[][] observed = new int[2][];
                final LongMatrix result = Matrices.callWithParallelMode(ParallelMode.AUTO, () -> Matrices.zipToLong(Collections.nCopies(count, row), values -> {
                    observed[values[0]] = values;
                    return (long) values[values.length - 1];
                }, true));

                assertArrayEquals(new long[] { 0L, 1L }, result.rowView(0));
                if (count == threshold && Matrices.IS_PARALLEL_STREAM_SUPPORTED) {
                    assertNotSame(observed[0], observed[1]);
                } else {
                    assertSame(observed[0], observed[1]);
                }
            }
        }

        @Test
        public void oneColumnObjectZipHonorsArraySharingAndOverwritesPreviousCallbackChanges() {
            final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { 0 }, new Object[] { 1 });
            final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { "first" }, new Object[] { "second" });
            for (final ParallelMode mode : ParallelMode.values()) {
                for (final boolean share : new boolean[] { false, true }) {
                    final Object[][] received = new Object[2][];
                    final Matrix<String> result = Matrices.callWithParallelMode(mode, () -> Matrices.zip(List.of(left, right), values -> {
                        received[(Integer) values[0]] = values;
                        final String value = (String) values[1];
                        values[1] = "modified";
                        return value;
                    }, share, Object.class, String.class));
                    assertArrayEquals(new String[] { "first", "second" }, result.columnCopy(0));
                    assertArrayEquals(new Object[] { "first", "second" }, right.columnCopy(0));
                    if (share && (mode != ParallelMode.FORCE_ON || !Matrices.IS_PARALLEL_STREAM_SUPPORTED)) {
                        assertSame(received[0], received[1]);
                    } else {
                        assertNotSame(received[0], received[1]);
                    }
                }
            }
        }

        @Test
        public void callbackArraysKeepTheirComponentTypeAndCanBeReturnedWhenSharingIsOff() {
            final int[] first = { 1 };
            final int[] second = { 2 };
            final Matrix<int[]> left = Matrix.wrap(int[].class, new int[][][] { { first, null }, { null, second } });
            final Matrix<int[]> right = Matrix.wrap(int[].class, new int[][][] { { second, first }, { second, first } });

            for (final ParallelMode mode : ParallelMode.values()) {
                final Matrix<int[][]> pairs = Matrices.callWithParallelMode(mode,
                        () -> Matrices.zip(List.of(left, right), values -> values, false, int[].class, int[][].class));
                assertSame(first, pairs.get(0, 0)[0]);
                assertSame(second, pairs.get(0, 0)[1]);
                assertArrayEquals(new int[][] { null, first }, pairs.get(0, 1));
                assertArrayEquals(new int[][] { second, first }, pairs.get(1, 1));
                assertNotSame(pairs.get(0, 0), pairs.get(0, 1));
                assertNotSame(pairs.get(0, 0), pairs.get(1, 0));
            }
        }
    }

    @Nested
    class ZipTests {

        private static final IllegalStateException ZIP_FAILURE = new IllegalStateException("zip callback");

        private static Matrix<Integer> integerGrid(final int rows, final int cols, final int seed) {
            final Integer[][] a = new Integer[rows][cols];
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    a[i][j] = seed * 1000 + i * cols + j;
                }
            }
            return Matrix.wrap(Integer.class, a);
        }

        private static <T> T abortZip() {
            throw ZIP_FAILURE;
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        private static void zipIncompatibleLongs(final List<LongMatrix> inputs) {
            Matrices.zipToObj(inputs, values -> 1, true, (Class) String.class);
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        private static void zipIncompatibleInts(final List<IntMatrix> inputs) {
            Matrices.zipToObj(inputs, values -> 1, true, (Class) String.class);
        }

        private static void checkDeferredFailureAllocation(final Class<? extends RuntimeException> type, final Runnable operation) {
            final long caller = failedAllocation(type, operation);
            // The outer array alone would take at least 512 KiB with compressed references.
            assertTrue(caller < 256 * 1024, () -> "Allocated " + caller + " bytes for a failed first cell");
        }

        private static long failedAllocation(final Class<? extends RuntimeException> type, final Runnable operation) {
            final Runnable check = () -> {
                final RuntimeException actual = assertThrows(type, operation::run);
                if (type == IllegalStateException.class) {
                    assertSame(ZIP_FAILURE, actual);
                }
            };
            check.run();
            final long[] bytes = allocatedBy(check);
            return bytes == null ? 0 : bytes[0] - bytes[1];
        }

        private static int checkMarker(final long value) {
            if (value != 0) {
                throw ZIP_FAILURE;
            }
            return 0;
        }

        private static void checkLateFailure(final Runnable zip) {
            assertSame(ZIP_FAILURE, assertThrows(IllegalStateException.class, zip::run));
        }

        private static String firstStringValue(final List<Matrix<String>> inputs, final boolean reuse) {
            return Matrices.zip(inputs, values -> values[0], reuse, String.class, String.class).get(0, 0);
        }

        @Test
        public void zipsPrimitiveAndGenericMatricesForTwoThreeAndCollectionInputs() throws Exception {
            // ByteMatrix: binary, ternary, 1-item, 2-item, 3-item collection
            assertEquals(ByteMatrix.wrap(new byte[][] { { 6, 8 }, { 10, 12 } }), Matrices.zip(byteMatrix1, byteMatrix2, (a, b) -> (byte) (a + b)));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 15, 18 }, { 21, 24 } }),
                    Matrices.zip(byteMatrix1, byteMatrix2, byteMatrix3, (a, b, c) -> (byte) (a + b + c)));
            assertEquals(byteMatrix1, Matrices.zip(List.of(byteMatrix1), (a, b) -> (byte) (a + b)));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 5, 12 }, { 21, 32 } }), Matrices.zip(List.of(byteMatrix1, byteMatrix2), (a, b) -> (byte) (a * b)));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 15, 18 }, { 21, 24 } }),
                    Matrices.zip(List.of(byteMatrix1, byteMatrix2, byteMatrix3), (a, b) -> (byte) (a + b)));

            // IntMatrix: binary, ternary, 1-item, 2-item, 3-item, 5-item collection
            assertEquals(IntMatrix.wrap(new int[][] { { 6, 8 }, { 10, 12 } }), Matrices.zip(intMatrix1, intMatrix2, (a, b) -> a + b));
            assertEquals(45, Matrices.zip(intMatrix1, intMatrix2, intMatrix3, (a, b, c) -> a * b * c).get(0, 0));
            assertEquals(intMatrix1, Matrices.zip(List.of(intMatrix1), (a, b) -> a + b));
            assertEquals(IntMatrix.wrap(new int[][] { { 6, 8 }, { 10, 12 } }), Matrices.zip(List.of(intMatrix1, intMatrix2), (a, b) -> a + b));
            assertEquals(IntMatrix.wrap(new int[][] { { 15, 18 }, { 21, 24 } }), Matrices.zip(List.of(intMatrix1, intMatrix2, intMatrix3), (a, b) -> a + b));
            final List<IntMatrix> manyInts = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                manyInts.add(IntMatrix.wrap(new int[][] { { i, i + 1 }, { i + 2, i + 3 } }));
            }
            assertEquals(10, Matrices.zip(manyInts, (a, b) -> a + b).get(0, 0));

            // LongMatrix: binary, ternary, 1-item, 2-item, 3-item collection
            assertEquals(LongMatrix.wrap(new long[][] { { 6L, 8L }, { 10L, 12L } }), Matrices.zip(longMatrix1, longMatrix2, (a, b) -> a + b));
            assertEquals(14L, Matrices.zip(longMatrix1, longMatrix2, longMatrix3, (a, b, c) -> a * b + c).get(0, 0));
            assertEquals(longMatrix1, Matrices.zip(List.of(longMatrix1), (a, b) -> a * b));
            assertEquals(LongMatrix.wrap(new long[][] { { 5L, 12L }, { 21L, 32L } }), Matrices.zip(List.of(longMatrix1, longMatrix2), (a, b) -> a * b));
            assertEquals(9L, Matrices.zip(List.of(longMatrix1, longMatrix2, longMatrix3), Math::max).get(0, 0));

            // DoubleMatrix: binary, ternary, 1-item, 2-item, 3-item collection
            assertEquals(6.0, Matrices.zip(doubleMatrix1, doubleMatrix2, (a, b) -> a + b).get(0, 0), 0.001);
            assertEquals(54.0, Matrices.zip(doubleMatrix1, doubleMatrix2, doubleMatrix3, (a, b, c) -> (a + b) * c).get(0, 0), 0.001);
            assertEquals(doubleMatrix1, Matrices.zip(List.of(doubleMatrix1), (a, b) -> a + b));
            assertEquals(5.0, Matrices.zip(List.of(doubleMatrix1, doubleMatrix2), (a, b) -> a * b).get(0, 0), 0.001);
            assertEquals(1.0, Matrices.zip(List.of(doubleMatrix1, doubleMatrix2, doubleMatrix3), Math::min).get(0, 0), 0.001);

            // Generic Matrix: binary/ternary same & target type, collection binary op & array function
            assertEquals("ae", Matrices.zip(stringMatrix1, stringMatrix2, (a, b) -> a + b).get(0, 0));
            assertEquals(2, Matrices.zip(stringMatrix1, stringMatrix2, (a, b) -> a.length() + b.length(), Integer.class).get(0, 0).intValue());
            assertEquals("aei", Matrices.zip(stringMatrix1, stringMatrix2, stringMatrix3, (a, b, c) -> a + b + c).get(0, 0));
            assertEquals(3,
                    Matrices.zip(stringMatrix1, stringMatrix2, stringMatrix3, (a, b, c) -> a.length() + b.length() + c.length(), Integer.class)
                            .get(0, 0)
                            .intValue());
            assertEquals(stringMatrix1, Matrices.zip(List.of(stringMatrix1), (a, b) -> a + b));
            assertEquals("ae", Matrices.zip(List.of(stringMatrix1, stringMatrix2), (a, b) -> a + b).get(0, 0));
            assertEquals("aei", Matrices.zip(List.of(stringMatrix1, stringMatrix2, stringMatrix3), (a, b) -> a + b).get(0, 0));
            assertEquals("a-e", Matrices.zip(List.of(stringMatrix1, stringMatrix2), arr -> String.join("-", arr), String.class).get(0, 0));
            assertEquals(2, Matrices.zip(List.of(stringMatrix1, stringMatrix2), arr -> arr.length, true, Integer.class).get(0, 0).intValue());

            // 1x1 and empty matrices
            assertEquals(15, Matrices.zip(IntMatrix.wrap(new int[][] { { 5 } }), IntMatrix.wrap(new int[][] { { 3 } }), (a, b) -> a * b).get(0, 0));
            assertTrue(Matrices.zip(IntMatrix.empty(), IntMatrix.empty(), (a, b) -> a + b).isEmpty());
        }

        @Test
        public void parallelZipOnLargeMatricesMatchesExpectedValues() {
            final int size = 100;
            final int[][] largeData1 = new int[size][size];
            final int[][] largeData2 = new int[size][size];

            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    largeData1[i][j] = i * size + j;
                    largeData2[i][j] = i * size + j + 1;
                }
            }

            final IntMatrix large1 = IntMatrix.wrap(largeData1);
            final IntMatrix large2 = IntMatrix.wrap(largeData2);

            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final IntMatrix result = Matrices.zip(large1, large2, (a, b) -> a + b);

            assertEquals(1, result.get(0, 0));
            assertEquals(size * size * 2 - 1, result.get(size - 1, size - 1));
        }

        @Test
        public void printsAndCombinesByteAndIntMatricesAcrossZipOverloads() {
            {
                final ByteMatrix mx = ByteMatrix.range((byte) 0, (byte) 8).reshape(2, 4);
                final Matrix<Byte> same = Matrices.zipToObj(N.asList(mx), a -> (byte) N.sum(a), Byte.class);
                final ByteMatrix doubled = Matrices.zip(N.asList(mx, mx), (i, j) -> (byte) (i + j));
                final ByteMatrix tripled = Matrices.zip(N.asList(mx, mx, mx), (i, j) -> (byte) (i + j));
                final ByteMatrix quadrupled = Matrices.zip(N.asList(mx, mx, mx, mx), (i, j) -> (byte) (i + j));
                final Matrix<Byte> boxedSum = Matrices.zipToObj(N.asList(mx, mx, mx, mx), a -> (byte) N.sum(a), Byte.class);
                final IntMatrix intSum = Matrices.zipToInt(N.asList(mx, mx, mx, mx), N::sum);

                assertEquals(Byte.valueOf((byte) 7), same.get(1, 3));
                assertEquals((byte) 14, doubled.get(1, 3));
                assertEquals((byte) 21, tripled.get(1, 3));
                assertEquals((byte) 28, quadrupled.get(1, 3));
                assertEquals(Byte.valueOf((byte) 28), boxedSum.get(1, 3));
                assertEquals(28, intSum.get(1, 3));

                assertDoesNotThrow(() -> {
                    mx.println();
                    same.println();
                    doubled.println();
                    tripled.println();
                    quadrupled.println();
                    boxedSum.println();
                    intSum.println();
                });
            }

            {
                final IntMatrix mx = IntMatrix.range(0, 8).reshape(2, 4);
                final Matrix<Integer> same = Matrices.zipToObj(N.asList(mx), a -> N.sum(a), Integer.class);
                final IntMatrix doubled = Matrices.zip(N.asList(mx, mx), (i, j) -> i + j);
                final IntMatrix tripled = Matrices.zip(N.asList(mx, mx, mx), (i, j) -> i + j);
                final IntMatrix quadrupled = Matrices.zip(N.asList(mx, mx, mx, mx), (i, j) -> i + j);
                final Matrix<Byte> byteSum = Matrices.zipToObj(N.asList(mx, mx, mx, mx), a -> (byte) N.sum(a), byte.class);
                final LongMatrix longSum = Matrices.zipToLong(N.asList(mx, mx, mx, mx), a -> (long) N.sum(a));

                assertEquals(Integer.valueOf(7), same.get(1, 3));
                assertEquals(14, doubled.get(1, 3));
                assertEquals(21, tripled.get(1, 3));
                assertEquals(28, quadrupled.get(1, 3));
                assertEquals(Byte.valueOf((byte) 28), byteSum.get(1, 3));
                assertEquals(28L, longSum.get(1, 3));

                assertDoesNotThrow(() -> {
                    mx.println();
                    same.println();
                    doubled.println();
                    tripled.println();
                    quadrupled.println();
                    byteSum.println();
                    longSum.println();
                });
            }
        }

        @Test
        public void genericCollectionZipHandlesMixedRuntimeTypesInEitherOrder() throws Exception {
            final Number[][] intData = new Integer[][] { { 1, 2 }, { 3, 4 } };
            final Number[][] doubleData = new Double[][] { { 0.5, 1.5 }, { 2.5, 3.5 } };

            final Matrix<Number> doubleFirst = Matrices.zip(N.asList(Matrix.wrap(doubleData), Matrix.wrap(intData)),
                    (a, b) -> a.doubleValue() + b.doubleValue());
            assertEquals(1.5d, doubleFirst.get(0, 0).doubleValue());
            assertEquals(7.5d, doubleFirst.get(1, 1).doubleValue());

            final Matrix<Number> intFirst = Matrices.zip(N.asList(Matrix.wrap(intData), Matrix.wrap(doubleData)), (a, b) -> a.doubleValue() + b.doubleValue());
            assertEquals(1.5d, intFirst.get(0, 0).doubleValue());
            assertEquals(7.5d, intFirst.get(1, 1).doubleValue());

            final Matrix<Double> viaFunction = Matrices.zip(N.asList(Matrix.wrap(intData), Matrix.wrap(doubleData)),
                    arr -> arr[0].doubleValue() + arr[1].doubleValue(), true, Double.class);
            assertEquals(1.5d, viaFunction.get(0, 0));
            assertEquals(7.5d, viaFunction.get(1, 1));
        }

        @Test
        public void collectionBinaryOperatorCommonElementTypeIsOrderIndependent() {
            final Matrix<Object> arrayListMatrix = Matrix.<Object> wrap((Object[][]) new ArrayList[][] { { new ArrayList<>() } });
            final Matrix<Object> vectorMatrix = Matrix.<Object> wrap((Object[][]) new java.util.Vector[][] { { new java.util.Vector<>() } });
            final Matrix<Object> interfaceMatrix = Matrix.<Object> wrap((Object[][]) new java.util.RandomAccess[][] { { new ArrayList<>() } });

            final Matrix<Object> firstOrder = Matrices.zip(List.of(arrayListMatrix, vectorMatrix, interfaceMatrix), (left, right) -> left);
            final Matrix<Object> secondOrder = Matrices.zip(List.of(arrayListMatrix, interfaceMatrix, vectorMatrix), (left, right) -> left);
            final Matrix<Object> thirdOrder = Matrices.zip(List.of(vectorMatrix, interfaceMatrix, arrayListMatrix), (left, right) -> left);

            assertEquals(java.util.RandomAccess.class, firstOrder.elementType());
            assertEquals(java.util.RandomAccess.class, secondOrder.elementType());
            assertEquals(java.util.RandomAccess.class, thirdOrder.elementType());
            assertThrows(ArrayStoreException.class,
                    () -> Matrices.zip(List.of(arrayListMatrix, vectorMatrix, interfaceMatrix), (left, right) -> "not RandomAccess"));
        }

        @Test
        public void binaryCollectionZipPreservesRuntimeDimensionForArrayValuedElements() {
            final Matrix<Object[]> strings = Matrix.wrap((Object[][][]) new String[][][] { { { "a" } } });
            final Matrix<Object[]> integers = Matrix.wrap((Object[][][]) new Integer[][][] { { { 1 } } });
            final Matrix<Object[]> longs = Matrix.wrap((Object[][][]) new Long[][][] { { { 2L } } });

            final Matrix<Object[]> zipped = Matrices.zip(List.of(strings, integers, longs), (left, right) -> left, Object[].class);

            final Object[][] row = zipped.rowCopy(0);
            assertArrayEquals(new Object[] { "a" }, row[0]);
            assertTrue(zipped.elementType().isArray());
        }

        @Test
        public void functionCollectionZipPreservesArrayValuedIntermediateTypeWithAndWithoutSharing() {
            final Matrix<Object[]> strings = Matrix.wrap((Object[][][]) new String[][][] { { { "a" }, { "b" } } });
            final Matrix<Object[]> integers = Matrix.wrap((Object[][][]) new Integer[][][] { { { 1 }, { 2 } } });
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);

            for (final boolean shareIntermediateArray : new boolean[] { false, true }) {
                final List<Object[][]> observedArguments = new ArrayList<>();
                final Matrix<String> result = Matrices.zip(List.of(strings, integers), (final Object[][] values) -> {
                    observedArguments.add(values);
                    return values[0][0] + ":" + values[1][0];
                }, shareIntermediateArray, Object[].class, String.class);

                assertArrayEquals(new String[] { "a:1", "b:2" }, result.rowCopy(0));
                assertEquals(2, observedArguments.size());
                assertEquals(shareIntermediateArray, observedArguments.get(0) == observedArguments.get(1));
            }
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void matrixCollectionZipVoidElementTypesThrowIaeWithExplicitMessage() {
            final Class voidType = void.class;
            final List<Matrix<String>> nonEmpty = Arrays.asList(stringMatrix1, stringMatrix2);
            final List<Matrix<String>> empty = Arrays.asList(Matrix.empty(String.class, 2), Matrix.empty(String.class, 2));

            for (final List<Matrix<String>> coll : Arrays.asList(nonEmpty, empty)) {
                assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                        () -> Matrices.zip(coll, (Throwables.BinaryOperator<String, RuntimeException>) (a, b) -> a, voidType)).getMessage());
                assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(coll, arr -> "x", false, voidType, String.class)).getMessage());
                assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(coll, arr -> null, String.class, voidType)).getMessage());
            }

            // Arguments are validated in signature order: invalid inputElementType is reported before null targetElementType.
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(nonEmpty, arr -> "x", true, voidType, (Class) null)).getMessage());
        }

        @Test
        public void objectZipValidatesTheResultTypeBeforeAllocatingItsMatrixSnapshot() {
            final Throwables.ByteNFunction<Void, RuntimeException> byteFunction = values -> null;
            final Throwables.IntNFunction<Void, RuntimeException> intFunction = values -> null;
            final Throwables.LongNFunction<Void, RuntimeException> longFunction = values -> null;
            final Throwables.DoubleNFunction<Void, RuntimeException> doubleFunction = values -> null;
            final Throwables.Function<Object[], Void, RuntimeException> objectFunction = values -> null;

            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(ByteMatrix.wrap(new byte[][] { { 1 } })), byteFunction, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(IntMatrix.wrap(new int[][] { { 1 } })), intFunction, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(LongMatrix.wrap(new long[][] { { 1 } })), longFunction, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(DoubleMatrix.wrap(new double[][] { { 1 } })), doubleFunction, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(rejectSnapshot(Matrix.wrap(Object.class, new Object[][] { { 1 } })), objectFunction, void.class)).getMessage());
        }

        @Test
        @SuppressWarnings("unchecked")
        public void zipValidatesResultRankBeforeSnapshotAndAllowsOneMoreDimensionForTheCallback() {
            final Class<Object> rank254 = (Class<Object>) Array.newInstance(Integer.class, new int[254]).getClass();
            final List<Matrix<Object>> empty = List.of(Matrix.empty(Object.class));

            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(ByteMatrix.empty()), values -> null, rank254));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(IntMatrix.empty()), values -> null, rank254));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(LongMatrix.empty()), values -> null, rank254));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(DoubleMatrix.empty()), values -> null, rank254));
            final Class<Object> rank255 = (Class<Object>) rank254.arrayType();
            final IllegalArgumentException invalidRank = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(withoutSnapshot(empty.get(0)), values -> null, rank255, String.class));
            assertTrue(invalidRank.getMessage().contains(rank255.getTypeName()));
            final Class<Object> rank253 = (Class<Object>) rank254.getComponentType();
            for (final int count : new int[] { 1, 9 }) {
                final Matrix<Object> result = Matrices.zipToObj(List.of(IntMatrix.wrap(new int[count][1])), values -> null, rank253);
                assertSame(rank253, result.elementType());
                assertSame(rank254, result.rowView(0).getClass());
            }
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(withoutSnapshot(empty.get(0)), values -> null, Object.class, rank254));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(withoutSnapshot(empty.get(0)), (a, b) -> a, rank254));
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(empty, rank254)).getMessage().contains("255"));
            assertSame(String.class, Matrices.zip(empty, values -> fail(), rank254, String.class).elementType());
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void collectionZipChecksInputTypeCompatibilityBeforeTheLaterTargetType() {
            final Matrix<Number> matrix = Matrix.copyOf(Number.class, new Number[][] { { 1 } });
            final Throwables.Function<Number[], String, RuntimeException> function = values -> "value";
            final Class<Number> incompatibleInputType = (Class) Integer.class;

            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(List.of(matrix), function, incompatibleInputType, (Class<String>) null));
            assertTrue(failure.getMessage().contains("not assignable to input element type java.lang.Integer"), failure.getMessage());
        }

        @SuppressWarnings("deprecation")
        @Test
        public void explicitInputTypeAvoidsTheLegacyCallbackArrayCastFailure() {
            final Matrix<Serializable> text = Matrix.wrap((Serializable[][]) new String[][] { { "text" } });
            final Matrix<Serializable> builder = Matrix.wrap((Serializable[][]) new StringBuilder[][] { { new StringBuilder("builder") } });
            final Throwables.Function<Serializable[], Integer, RuntimeException> function = values -> values.length;

            assertThrows(ClassCastException.class, () -> Matrices.zip(List.of(text, builder), function, Integer.class));
            assertEquals(2, Matrices.zip(List.of(text, builder), function, Serializable.class, Integer.class).get(0, 0));
        }

        @Test
        public void allObjectCollectionZipFactoriesKeepShapeTypeAndIndependentRows() {
            final Throwables.ByteNFunction<String, RuntimeException> bytes = values -> "source";
            final Throwables.IntNFunction<String, RuntimeException> ints = values -> "source";
            final Throwables.LongNFunction<String, RuntimeException> longs = values -> "source";
            final Throwables.DoubleNFunction<String, RuntimeException> doubles = values -> "source";
            final Throwables.BinaryOperator<String, RuntimeException> fold = (left, right) -> left;
            final Throwables.Function<String[], String, RuntimeException> objects = values -> values[0];

            for (final int[] shape : new int[][] { { 2, 2 }, { 3, 0 }, { 0, 3 } }) {
                final int rows = shape[0];
                final int columns = shape[1];
                final Matrix<String> input = Matrix.empty(String.class).resize(rows, columns, "source");
                final List<Matrix<String>> results = List.of(Matrices.zipToObj(List.of(ByteMatrix.empty().resize(rows, columns)), bytes, true, String.class),
                        Matrices.zipToObj(List.of(IntMatrix.empty().resize(rows, columns)), ints, true, String.class),
                        Matrices.zipToObj(List.of(LongMatrix.empty().resize(rows, columns)), longs, true, String.class),
                        Matrices.zipToObj(List.of(DoubleMatrix.empty().resize(rows, columns)), doubles, true, String.class),
                        Matrices.zip(List.of(input), fold, String.class), Matrices.zip(List.of(input), objects, true, String.class, String.class));

                for (final Matrix<String> result : results) {
                    assertEquals(rows, result.rowCount());
                    assertEquals(columns, result.columnCount());
                    assertSame(String.class, result.elementType());
                    if (rows > 1) {
                        assertNotSame(result.rowView(0), result.rowView(1));
                    }
                    if (rows > 0 && columns > 0) {
                        result.set(0, 0, "result-only");
                        assertEquals("source", result.get(1, 0));
                        assertEquals("source", input.get(0, 0));
                    }
                }
            }
        }

        @Test
        public void typedGenericCollectionZipUsesDeclaredArrayTypesAndPreservesShape() {
            final Matrix<Number> first = Matrix.wrap(Number.class, new Number[][] { { 1, 2 } });
            final Matrix<Number> second = Matrix.wrap(Number.class, new Number[][] { { 0.5, 1.5 } });

            final Matrix<Number> sums = Matrices.zip(List.of(first, second), (left, right) -> left.doubleValue() + right.doubleValue(), Number.class);
            assertEquals(Number.class, sums.elementType());
            assertArrayEquals(new Number[] { 1.5, 3.5 }, sums.rowCopy(0));

            final Matrix<String> joined = Matrices.zip(List.of(first, second), values -> values[0] + ":" + values[1], Number.class, String.class);
            assertEquals(String.class, joined.elementType());
            assertArrayEquals(new String[] { "1:0.5", "2:1.5" }, joined.rowCopy(0));

            final Matrix<Number> zeroByThree = Matrix.empty(Number.class, 3);
            assertShape(Matrices.zip(List.of(zeroByThree), (left, right) -> left, Number.class), 0, 3);
            assertShape(Matrices.zip(List.of(zeroByThree), values -> "unused", Number.class, String.class), 0, 3);
        }

        @Test
        public void collectionZipEstimatesWorkAcrossEveryInput() {
            final int size = 8;
            final int side = 32;
            final List<IntMatrix> inputs = new ArrayList<>();
            for (int k = 0; k < size; k++) {
                inputs.add(IntMatrix.random(side, side));
            }
            final IntMatrix first = inputs.get(0);

            assertEquals((long) side * side * size, first.elementCount() * size);
            Matrices.runWithParallelMode(ParallelMode.AUTO, () -> {
                assertFalse(Matrices.shouldRunInParallel(first));
                assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(first, first.elementCount() * size));
            });

            final Set<Thread> autoThreads = ConcurrentHashMap.newKeySet();
            final AtomicReference<IntMatrix> sum = new AtomicReference<>();
            Matrices.runWithParallelMode(ParallelMode.AUTO, () -> sum.set(Matrices.zip(inputs, (x, y) -> {
                autoThreads.add(Thread.currentThread());
                return x + y;
            })));
            final IntMatrix summed = sum.get();

            assertEquals(side, summed.rowCount());
            assertEquals(side, summed.columnCount());
            int expected = 0;
            for (final IntMatrix input : inputs) {
                expected += input.get(0, 0);
            }
            assertEquals(expected, summed.get(0, 0));

            final Set<Thread> forcedThreads = ConcurrentHashMap.newKeySet();
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> Matrices.zip(inputs, (x, y) -> {
                forcedThreads.add(Thread.currentThread());
                return x + y;
            }));
            if (forcedThreads.size() > 1) {
                for (int attempt = 0; attempt < 10 && autoThreads.size() <= 1; attempt++) {
                    Matrices.runWithParallelMode(ParallelMode.AUTO, () -> Matrices.zip(inputs, (x, y) -> {
                        autoThreads.add(Thread.currentThread());
                        return x + y;
                    }));
                }
                assertTrue(autoThreads.size() > 1, "AUTO should parallelize once the combined work reaches the threshold");
            }
        }

        @Test
        public void objectCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            final var second = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<Integer[], Thread>();
            final var freshArrays = ConcurrentHashMap.<Integer[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zip(List.of(first, second), (Integer[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return values[0] + values[1];
            }, true, Integer.class);
            assertEquals(Matrix.wrap(new Integer[][] { { 6, 8 }, { 10, 12 } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zip(List.of(first, second), (Integer[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return values[0] + values[1];
            }, false, Integer.class);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } }), first);
            assertEquals(Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } }), second);
        }

        @Test
        public void typedArrayZipPassesAFreshExactlyTypedArrayPerCellInIterationOrder() {
            final Matrix<Integer> m1 = integerGrid(3, 4, 1);
            final Matrix<Integer> m2 = integerGrid(3, 4, 2);
            final Matrix<Integer> m3 = integerGrid(3, 4, 3);
            final Map<Object, Boolean> seen = Collections.synchronizedMap(new IdentityHashMap<>());

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                seen.clear();
                final Matrix<String> joined = underParallelMode(mode, () -> Matrices.<Number, String, RuntimeException> zip(List.of(m1, m2, m3), arr -> {
                    assertEquals(Number[].class, arr.getClass());
                    seen.put(arr, Boolean.TRUE);
                    return arr[0] + "-" + arr[1] + "-" + arr[2];
                }, Number.class, String.class));

                assertEquals(12, seen.size(), mode + ": one distinct callback array per cell");
                assertEquals(String.class, joined.elementType());
                assertEquals("1000-2000-3000", joined.get(0, 0));
                assertEquals("1011-2011-3011", joined.get(2, 3));
            }
        }

        @Test
        public void typedArrayZipSkipsEmptyShapesAndPassesOneElementArraysForASingleMatrix() {
            final AtomicInteger calls = new AtomicInteger();

            for (final Matrix<Integer> empty : List.of(Matrix.empty(Integer.class, 3), integerGrid(3, 0, 0))) {
                final Matrix<String> result = Matrices.<Integer, String, RuntimeException> zip(List.of(empty, empty), arr -> {
                    calls.incrementAndGet();
                    return "x";
                }, Integer.class, String.class);

                assertEquals(empty.rowCount(), result.rowCount());
                assertEquals(empty.columnCount(), result.columnCount());
            }

            assertEquals(0, calls.get());

            final Matrix<Integer> single = integerGrid(2, 2, 4);
            final Matrix<Integer> lengths = Matrices.<Integer, Integer, RuntimeException> zip(List.of(single), arr -> arr.length * 100 + arr[0] % 10,
                    Integer.class, Integer.class);
            assertArrayEquals(new Integer[] { 100, 101 }, lengths.rowCopy(0));
            assertArrayEquals(new Integer[] { 102, 103 }, lengths.rowCopy(1));
        }

        @Test
        public void typedArrayZipChecksInputTypeOnlyAgainstNonEmptyInputs() {
            final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "a" } });
            final Matrix<Integer> ints = integerGrid(1, 1, 5);
            @SuppressWarnings({ "rawtypes", "unchecked" })
            final List<Matrix<? extends Integer>> mixed = (List) List.of(ints, strings);

            final IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.<Integer, String, RuntimeException> zip(mixed, arr -> "x", Integer.class, String.class));
            assertTrue(e.getMessage().contains("coll[1]"), e.getMessage());

            @SuppressWarnings({ "rawtypes", "unchecked" })
            final List<Matrix<? extends Integer>> emptyMixed = (List) List.of(Matrix.empty(Integer.class, 2), Matrix.empty(String.class, 2));
            final Matrix<String> empty = Matrices.<Integer, String, RuntimeException> zip(emptyMixed, arr -> "x", Integer.class, String.class);
            assertEquals(0, empty.rowCount());
            assertEquals(2, empty.columnCount());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void inferredTypeFoldCopiesASingleMatrixWithoutInvokingTheOperator() {
            final Matrix<Integer> m = integerGrid(2, 3, 6);
            final AtomicInteger calls = new AtomicInteger();

            final Matrix<Integer> copy = Matrices.<Integer, RuntimeException> zip(List.of(m), (a, b) -> {
                calls.incrementAndGet();
                return a;
            });

            assertEquals(0, calls.get());
            assertArrayEquals(m.rowCopy(1), copy.rowCopy(1));
            assertNotSame(m.a[0], copy.a[0]);
            copy.set(0, 0, -1);
            assertEquals(6000, m.get(0, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void inferredTypeFoldFoldsEachCellInIterationOrderInBothModes() {
            final List<Matrix<String>> parts = new ArrayList<>();

            for (int k = 0; k < 5; k++) {
                final String[][] a = new String[40][30];

                for (int i = 0; i < 40; i++) {
                    for (int j = 0; j < 30; j++) {
                        a[i][j] = Integer.toString(k);
                    }
                }

                parts.add(Matrix.wrap(String.class, a));
            }

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                final Matrix<String> folded = underParallelMode(mode, () -> Matrices.<String, RuntimeException> zip(parts, (a, b) -> "(" + a + b + ")"));
                assertEquals("((((01)2)3)4)", folded.get(0, 0), mode.toString());
                assertEquals("((((01)2)3)4)", folded.get(39, 29), mode.toString());
                assertEquals(String.class, folded.elementType());
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void inferredTypeArrayZipsSkipEmptyShapesAndPassOneElementArraysForASingleMatrix() {
            final AtomicInteger calls = new AtomicInteger();
            final Matrix<Integer> empty = integerGrid(4, 0, 0);

            final Matrix<String> r1 = Matrices.<Integer, String, RuntimeException> zip(List.of(empty, empty, empty), arr -> {
                calls.incrementAndGet();
                return "x";
            }, String.class);
            final Matrix<String> r2 = Matrices.<Integer, String, RuntimeException> zip(List.of(empty), arr -> {
                calls.incrementAndGet();
                return "x";
            }, true, String.class);

            assertEquals(0, calls.get());
            assertEquals(4, r1.rowCount());
            assertEquals(0, r1.columnCount());
            assertEquals(4, r2.rowCount());

            final Matrix<Integer> single = integerGrid(1, 3, 7);

            for (final boolean share : new boolean[] { false, true }) {
                final Matrix<Integer> lengths = Matrices.<Integer, Integer, RuntimeException> zip(List.of(single), arr -> {
                    assertEquals(Integer[].class, arr.getClass());
                    return arr.length;
                }, share, Integer.class);
                assertArrayEquals(new Integer[] { 1, 1, 1 }, lengths.rowCopy(0));
            }

            final Matrix<Integer> viaConvenience = Matrices.<Integer, Integer, RuntimeException> zip(List.of(single), arr -> arr.length, Integer.class);
            assertArrayEquals(new Integer[] { 1, 1, 1 }, viaConvenience.rowCopy(0));
            assertSame(Integer.class, viaConvenience.elementType());
        }

        @Test
        public void threeInputsFoldLeftToRightForEveryResultType() {
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 1, 2, 3, 4 } });
            final LongMatrix longs = LongMatrix.wrap(new long[][] { { 1, 2, 3, 4 } });
            final DoubleMatrix doubles = DoubleMatrix.wrap(new double[][] { { 1, 2, 3, 4 } });
            assertEquals(-4, Matrices.zip(List.of(bytes, bytes, bytes), (x, y) -> (byte) (x - y)).get(0, 3));
            assertEquals(-4L, Matrices.zip(List.of(longs, longs, longs), (x, y) -> x - y).get(0, 3));
            assertEquals(-4d, Matrices.zip(List.of(doubles, doubles, doubles), (x, y) -> x - y).get(0, 3));

            final IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } });
            final IntMatrix b = IntMatrix.wrap(new int[][] { { 10, 20, 30, 40 } });
            final List<Integer> rightOperands = new ArrayList<>();
            final IntMatrix result = Matrices.zip(List.of(a, b, a), (x, y) -> {
                rightOperands.add(y);
                return x - y;
            });
            assertEquals(List.of(10, 1, 20, 2, 30, 3, 40, 4), rightOperands);
            assertEquals(IntMatrix.wrap(new int[][] { { -10, -20, -30, -40 } }), result);

            final Matrix<Integer> integers = Matrix.wrap(Integer.class, new Integer[][] { { 10, 20, 30, 40 } });
            final Matrix<Double> fractions = Matrix.wrap(Double.class, new Double[][] { { 0.5, 2.5, 3.5, 4.5 } });
            final Matrix<Number> numbers = Matrices.zip(List.of(integers, fractions, integers), (x, y) -> x.doubleValue() - y.doubleValue(), Number.class);
            assertSame(Number.class, numbers.elementType());
            assertEquals(-2.5d, numbers.get(0, 1).doubleValue());
            numbers.set(0, 1, 3L);
            assertEquals(20, integers.get(0, 1));
        }

        @Test
        public void failureDuringSecondApplicationStopsTheSequentialFold() {
            final IntMatrix input = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } });
            final IOException failure = new IOException();
            final List<Integer> seen = new ArrayList<>();
            assertSame(failure, assertThrows(IOException.class, () -> Matrices.zip(List.of(input, input, input), (x, y) -> {
                seen.add(x);
                if (seen.size() == 2) {
                    throw failure;
                }
                return x + y;
            })));
            assertEquals(List.of(1, 2), seen);
        }

        @Test
        public void twoInputFoldUsesTheRequestedTypeForResultsAndPreservesEmptyShapes() {
            final Matrix<Integer> left = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            final Matrix<Double> right = Matrix.wrap(Double.class, new Double[][] { { 0.5, 1.5 } });
            for (final ParallelMode mode : ParallelMode.values()) {
                final Matrix<Number> result = Matrices.callWithParallelMode(mode,
                        () -> Matrices.zip(List.of(left, right), (a, b) -> a.doubleValue() - b.doubleValue(), Number.class));
                assertSame(Number[].class, result.rowView(0).getClass());
                assertArrayEquals(new Number[] { 0.5, 0.5 }, result.rowView(0));
            }

            final Matrix<Number> empty = Matrices.zip(List.of(Matrix.empty(Integer.class, 5), Matrix.empty(Double.class, 5)), (a, b) -> a, Number.class);
            assertEquals(5, empty.columnCount());
            assertSame(Number.class, empty.elementType());
        }

        @Test
        public void singletonFoldCopiesRowsAndPreservesArrayValuedElements() {
            final int[] item = { 3 };
            final Matrix<int[]> input = Matrix.wrap(int[].class, new int[][][] { { item } });
            final Matrix<int[]> copy = Matrices.zip(List.of(input), (a, b) -> fail(), int[].class);
            final Matrix<Object> widened = Matrices.zip(List.of(input), (a, b) -> fail(), Object.class);

            assertNotSame(input.rowView(0), copy.rowView(0));
            assertSame(int[][].class, copy.rowView(0).getClass());
            assertSame(item, copy.get(0, 0));
            assertSame(item, widened.get(0, 0));
            widened.set(0, 0, "changed");
            assertSame(item, input.get(0, 0));
        }

        @Test
        public void sequentialZipsWaitForTheFirstCellBeforeAllocatingATallRowTable() {
            final IntMatrix ints = IntMatrix.wrap(new int[131_072][1]);
            final List<IntMatrix> inputs = List.of(ints, ints, ints);
            final Matrix<Integer> boxed = ints.boxed();
            final List<Matrix<Integer>> objects = List.of(boxed, boxed, boxed);

            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zip(inputs, (x, y) -> abortZip()));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToLong(ints, ints, (x, y) -> abortZip()));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToDouble(ints, ints, ints, (x, y, z) -> abortZip()));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToLong(inputs, values -> abortZip(), true));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToObj(inputs, values -> abortZip(), false, int[].class));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zip(objects, (x, y) -> abortZip(), Integer.class));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zip(objects, values -> abortZip(), true, Integer.class, String.class));

            // A completed callback still has to pass unboxing or runtime component checks.
            checkDeferredFailureAllocation(NullPointerException.class, () -> Matrices.zipToLong(ints, ints, (x, y) -> null));
            checkDeferredFailureAllocation(ArrayStoreException.class, () -> zipIncompatibleInts(inputs));
        }

        @Test
        public void sequentialByteLongAndDoubleZipsDeferTallTablesUntilTheFirstValidCell() {
            final int rows = 1 << 17;
            final ByteMatrix bytes = ByteMatrix.newBlankResult(rows, 1);
            final List<ByteMatrix> byteInputs = List.of(bytes, bytes, bytes);
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zip(byteInputs, (x, y) -> abortZip()));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToInt(bytes, bytes, (x, y) -> abortZip()));
            checkDeferredFailureAllocation(NullPointerException.class, () -> Matrices.zipToInt(bytes, bytes, bytes, (x, y, z) -> null));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToInt(byteInputs, values -> abortZip(), false));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToObj(byteInputs, values -> abortZip(), true, String.class));

            final LongMatrix longs = LongMatrix.newBlankResult(rows, 1);
            final List<LongMatrix> longInputs = List.of(longs, longs, longs);
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zip(longInputs, (x, y) -> abortZip()));
            checkDeferredFailureAllocation(NullPointerException.class, () -> Matrices.zipToDouble(longs, longs, (x, y) -> null));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToDouble(longs, longs, longs, (x, y, z) -> abortZip()));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToDouble(longInputs, values -> abortZip(), true));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToObj(longInputs, values -> abortZip(), false, int[].class));

            final DoubleMatrix doubles = DoubleMatrix.newBlankResult(rows, 1);
            final List<DoubleMatrix> doubleInputs = List.of(doubles, doubles, doubles);
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zip(doubleInputs, (x, y) -> abortZip()));
            checkDeferredFailureAllocation(IllegalStateException.class, () -> Matrices.zipToObj(doubleInputs, values -> abortZip(), true, String.class));
        }

        @Test
        public void oneBudgetedTaskDefersTheTableEvenWhenParallelExecutionWasRequested() {
            // Each callback array is just over 4 MiB. Only one fits the 8 MiB task budget.
            final int inputs = (1 << 19) + 1;
            final List<LongMatrix> small = Collections.nCopies(inputs, LongMatrix.newBlankResult(1, 1));
            final List<LongMatrix> tall = Collections.nCopies(inputs, LongMatrix.newBlankResult(1 << 17, 1));

            for (final ParallelMode mode : List.of(ParallelMode.AUTO, ParallelMode.FORCE_ON)) {
                Matrices.setParallelMode(mode);
                final long baseline = failedAllocation(IllegalStateException.class, () -> Matrices.zipToDouble(small, values -> abortZip(), true));
                final long failed = failedAllocation(IllegalStateException.class, () -> Matrices.zipToDouble(tall, values -> abortZip(), true));
                final long unboxed = failedAllocation(NullPointerException.class, () -> Matrices.zipToDouble(tall, values -> null, false));
                final long incompatible = failedAllocation(ArrayStoreException.class, () -> zipIncompatibleLongs(tall));

                assertTrue(failed - baseline < 256 * 1024, mode + " allocated a table before the callback");
                assertTrue(unboxed - baseline < 256 * 1024, mode + " allocated a table before unboxing");
                assertTrue(incompatible - baseline < 256 * 1024, mode + " allocated a table before checking the result type");
            }
        }

        @Test
        public void emptyZipsKeepBothDimensionsAndTheExactRowTypeWithoutCallingTheFunction() {
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                for (final IntMatrix ints : List.of(IntMatrix.empty(), IntMatrix.random(0, Integer.MAX_VALUE), IntMatrix.random(3, 0))) {
                    final List<IntMatrix> inputs = List.of(ints, ints, ints);
                    final Matrix<Integer> boxed = ints.boxed();
                    final List<Matrix<Integer>> objects = List.of(boxed, boxed, boxed);

                    final Matrix<int[]> arrays = Matrices.zipToObj(inputs, values -> abortZip(), true, int[].class);
                    final Matrix<Integer> scalars = Matrices.zip(objects, values -> abortZip(), false, Integer.class, int.class);
                    assertSame(int[][][].class, arrays.unsafeBackingArray().getClass());
                    assertSame(Integer[][].class, scalars.unsafeBackingArray().getClass());

                    for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(arrays, scalars, Matrices.zip(inputs, (x, y) -> abortZip()),
                            Matrices.zipToDouble(ints, ints, (x, y) -> abortZip()), Matrices.zipToLong(ints, ints, ints, (x, y, z) -> abortZip()),
                            Matrices.zipToDouble(inputs, values -> abortZip(), true), Matrices.zip(objects, (x, y) -> abortZip(), int.class))) {
                        assertEquals(ints.rowCount(), result.rowCount());
                        assertEquals(ints.columnCount(), result.columnCount());
                        if (ints.rowCount() > 0) {
                            assertNotSame(result.rowView(0), result.rowView(1));
                        }
                    }
                }
            }
        }

        @Test
        public void wideningZipsPropagateFailuresAfterAFullCallbackBatch() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final int marker = 1 + Matrices.MAX_CALLBACK_BATCH_CELLS;
            final int width = (marker + 1) * Math.min(128, Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT);
            final ByteMatrix b = ByteMatrix.wrap(new byte[1][width]);
            final IntMatrix i = IntMatrix.wrap(new int[1][width]);
            final LongMatrix l = LongMatrix.wrap(new long[1][width]);
            b.set(0, marker, (byte) 1);
            i.set(0, marker, 1);
            l.set(0, marker, 1L);

            checkLateFailure(() -> Matrices.zipToInt(b, b, (x, y) -> checkMarker(x + y)));
            checkLateFailure(() -> Matrices.zipToInt(b, b, b, (x, y, z) -> checkMarker(x + y + z)));
            checkLateFailure(() -> Matrices.zipToLong(i, i, (x, y) -> (long) checkMarker(x + y)));
            checkLateFailure(() -> Matrices.zipToLong(i, i, i, (x, y, z) -> (long) checkMarker(x + y + z)));
            checkLateFailure(() -> Matrices.zipToDouble(i, i, (x, y) -> (double) checkMarker(x + y)));
            checkLateFailure(() -> Matrices.zipToDouble(i, i, i, (x, y, z) -> (double) checkMarker(x + y + z)));
            checkLateFailure(() -> Matrices.zipToDouble(l, l, (x, y) -> (double) checkMarker(x + y)));
            checkLateFailure(() -> Matrices.zipToDouble(l, l, l, (x, y, z) -> (double) checkMarker(x + y + z)));
        }

        @Test
        public void allColumnBandsShareTheSameTypedTable() {
            final IntMatrix input = IntMatrix.range(0, 65_537);
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                assertEquals(LongMatrix.range(1, 65_538), Matrices.zipToLong(input, input, (x, y) -> y + 1L));
                final Matrix<int[]> pairs = Matrices.zipToObj(List.of(input, input), values -> values, false, int[].class);
                assertSame(int[][][].class, pairs.unsafeBackingArray().getClass());
                for (int j = 0; j < input.columnCount(); j++) {
                    assertArrayEquals(new int[] { j, j }, pairs.get(0, j));
                }
            }
        }

        @Test
        public void defaultZipAllowsKeepingEachTypedInputBufferEvenForArrayValuedCells() {
            final int size = 65;
            final int[][][] cells = new int[size][size][1];
            final Matrix<int[]> input = Matrix.wrap(int[].class, cells);
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                final Matrix<int[][]> result = Matrices.zip(List.of(input, input), values -> values, int[].class, int[][].class);

                for (int i = 0; i < size; i++) {
                    for (int j = 0; j < size; j++) {
                        final int[][] values = result.get(i, j);
                        assertSame(int[][].class, values.getClass());
                        assertEquals(2, values.length);
                        assertSame(cells[i][j], values[0]);
                        assertSame(cells[i][j], values[1]);
                        values[0] = null;
                        assertSame(cells[i][j], input.get(i, j));
                        if (j > 0) {
                            assertNotSame(result.get(i, j - 1), values);
                        }
                    }
                }
            }
        }

        @Test
        public void oneCellZipRequiresOnlyOneTypedInputBuffer() {
            final Matrix<String> input = Matrix.wrap(String.class, new String[][] { { "value" } });
            final List<Matrix<String>> many = Collections.nCopies(131072, input);
            assertEquals("value", firstStringValue(List.of(input), true));
            assertEquals("value", firstStringValue(List.of(input), false));

            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads && threads.isThreadAllocatedMemorySupported()
                    && threads.isThreadAllocatedMemoryEnabled()) {
                final long before = threads.getCurrentThreadAllocatedBytes();
                final String shared = firstStringValue(many, true);
                final long middle = threads.getCurrentThreadAllocatedBytes();
                final String separate = firstStringValue(many, false);
                final long end = threads.getCurrentThreadAllocatedBytes();
                assertEquals("value", shared);
                assertEquals(shared, separate);
                // A redundant empty template would add at least 512 KiB, regardless of the VM's reference size.
                assertTrue(end - middle < middle - before + 131072, "Extra bytes allocated: " + ((end - middle) - (middle - before)));
            } else {
                assertEquals("value", firstStringValue(many, false));
            }
        }

        @Test
        public void expensiveCollectionZipReusesTheSameOutputRowAcrossPartialBatches() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final int rows = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 1;
            final IntMatrix values = IntMatrix.empty().resize(rows, 37, 1);
            final List<IntMatrix> inputs = Collections.nCopies(1000, values);
            final IntMatrix folded = Matrices.zip(inputs, Integer::sum);
            assertEquals(IntMatrix.empty().resize(rows, 37, 1000), folded);
        }

        @Test
        public void binaryCollectionZipIgnoresSharedEmptyPlaceholderType() {
            final Matrix<String> sharedEmpty = Matrix.empty(String.class);
            final Matrix<String> typedEmpty = Matrix.wrap(new String[0][0]);
            final Matrix<String> singletonShared = Matrices.zip(List.of(sharedEmpty), (left, right) -> left, String.class);
            final Matrix<String> onlyShared = Matrices.zip(List.of(sharedEmpty, sharedEmpty), (left, right) -> left, String.class);

            final Matrix<String> sharedFirst = Matrices.zip(List.of(sharedEmpty, typedEmpty, sharedEmpty), (left, right) -> left, String.class).resize(1, 1);
            final Matrix<String> typedFirst = Matrices.zip(List.of(typedEmpty, sharedEmpty), (left, right) -> left, String.class).resize(1, 1);
            final Matrix<String> chained = Matrices.zip(List.of(onlyShared, typedEmpty), (left, right) -> left, String.class).resize(1, 1);

            assertEquals(sharedEmpty, singletonShared);
            assertEquals(sharedEmpty, onlyShared);
            assertEquals(String.class, sharedFirst.rowView(0).getClass().getComponentType());
            assertEquals(String.class, typedFirst.rowView(0).getClass().getComponentType());
            assertEquals(String.class, chained.rowView(0).getClass().getComponentType());
        }

        @Test
        public void reportsCallerParameterNamesForEmptyNullAndMismatchedCollectionElements() {
            final String expected = "'coll' cannot be null or empty";
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(Collections.<IntMatrix> emptyList(), (a, b) -> a + b)).getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToLong(Collections.<IntMatrix> emptyList(), arr -> 0L)).getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Collections.<ByteMatrix> emptyList(), arr -> 0, Integer.class))
                            .getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(Collections.<Matrix<String>> emptyList(), (a, b) -> a, String.class))
                            .getMessage());
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(Collections.<Matrix<Integer>> emptyList(), (a, b) -> a + b));

            assertEquals("'matrices' cannot be null or empty",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.<IntMatrix> emptyList())).getMessage());
            assertEquals("'matrices' cannot be null or empty",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Collections.<IntMatrix> emptyList())).getMessage());

            final List<IntMatrix> withNull = Arrays.asList(intMatrix1, null, intMatrix3);
            final IllegalArgumentException nullEx = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(withNull, (a, b) -> a + b));
            assertEquals("coll[1] is null", nullEx.getMessage());
            assertFalse(nullEx.getMessage().contains("different shapes"));
            assertEquals("matrices[1] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(withNull)).getMessage());

            final List<IntMatrix> shapeMismatchAtTwo = new java.util.LinkedList<>(List.of(intMatrix1, intMatrix1, IntMatrix.wrap(new int[][] { { 1 } })));
            assertEquals("Cannot zip matrices with different shapes: coll[0] is 2x2 but coll[2] is 1x1",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(shapeMismatchAtTwo, (a, b) -> a + b)).getMessage());

            final IntMatrix differentShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(intMatrix1, differentShape, (a, b) -> a + b));

            final Matrix<Number> numbers = Matrix.copyOf(Number.class, new Number[][] { { 1 } });
            @SuppressWarnings({ "unchecked", "rawtypes" })
            final Matrix<Number> integers = (Matrix) Matrix.copyOf(Integer.class, new Integer[][] { { 2 } });
            final Throwables.Function<Number[], String, RuntimeException> function = values -> "value";
            @SuppressWarnings({ "unchecked", "rawtypes" })
            final IllegalArgumentException typeMismatchAtZero = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(List.of(numbers, integers), function, (Class) Integer.class, String.class));
            assertTrue(typeMismatchAtZero.getMessage().startsWith("coll[0] declares element type java.lang.Number,"), typeMismatchAtZero.getMessage());

            final Throwables.BinaryOperator<Number, RuntimeException> fold = (a, b) -> a;
            @SuppressWarnings({ "unchecked", "rawtypes" })
            final IllegalArgumentException foldTypeMismatch = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(List.of(integers, numbers), fold, (Class) Integer.class));
            assertTrue(foldTypeMismatch.getMessage().startsWith("coll[1] declares element type java.lang.Number,"), foldTypeMismatch.getMessage());
        }

        @Test
        public void rejectsNullZipArgumentsAcrossAllOverloads() {
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(N.asList(byteMatrix1, byteMatrix2), (Throwables.ByteBinaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(N.asList(byteMatrix1, byteMatrix2),
                    (Throwables.ByteNFunction<Integer, RuntimeException>) null, false, Integer.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(byteMatrix1, byteMatrix2), arr -> (int) arr[0], false, (Class<Integer>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToInt(byteMatrix1, byteMatrix2, (Throwables.ByteBiFunction<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToInt(byteMatrix1, byteMatrix2, byteMatrix3, (Throwables.ByteTriFunction<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToInt(N.asList(byteMatrix1, byteMatrix2), (Throwables.ByteNFunction<Integer, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToInt(N.asList(byteMatrix1, byteMatrix2), (Throwables.ByteNFunction<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(byteMatrix1, byteMatrix2), (Throwables.ByteNFunction<Integer, RuntimeException>) null, Integer.class));

            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(N.asList(intMatrix1, intMatrix2), (Throwables.IntBinaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(intMatrix1, intMatrix2), (Throwables.IntNFunction<Integer, RuntimeException>) null, false, Integer.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(intMatrix1, intMatrix2), arr -> arr[0], false, (Class<Integer>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToLong(intMatrix1, intMatrix2, (Throwables.IntBiFunction<Long, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToLong(intMatrix1, intMatrix2, intMatrix3, (Throwables.IntTriFunction<Long, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToLong(N.asList(intMatrix1, intMatrix2), (Throwables.IntNFunction<Long, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(intMatrix1, intMatrix2, (Throwables.IntBiFunction<Double, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(intMatrix1, intMatrix2, intMatrix3, (Throwables.IntTriFunction<Double, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(N.asList(intMatrix1, intMatrix2), (Throwables.IntNFunction<Double, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToLong(N.asList(intMatrix1, intMatrix2), (Throwables.IntNFunction<Long, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(N.asList(intMatrix1, intMatrix2), (Throwables.IntNFunction<Double, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(intMatrix1, intMatrix2), (Throwables.IntNFunction<Integer, RuntimeException>) null, Integer.class));

            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(N.asList(longMatrix1, longMatrix2), (Throwables.LongBinaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(longMatrix1, longMatrix2), (Throwables.LongNFunction<Long, RuntimeException>) null, false, Long.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(N.asList(longMatrix1, longMatrix2), arr -> arr[0], false, (Class<Long>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(longMatrix1, longMatrix2, (Throwables.LongBiFunction<Double, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(longMatrix1, longMatrix2, longMatrix3, (Throwables.LongTriFunction<Double, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(N.asList(longMatrix1, longMatrix2), (Throwables.LongNFunction<Double, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToDouble(N.asList(longMatrix1, longMatrix2), (Throwables.LongNFunction<Double, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(longMatrix1, longMatrix2), (Throwables.LongNFunction<Long, RuntimeException>) null, Long.class));

            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(N.asList(doubleMatrix1, doubleMatrix2), (Throwables.DoubleBinaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(N.asList(doubleMatrix1, doubleMatrix2),
                    (Throwables.DoubleNFunction<Double, RuntimeException>) null, false, Double.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(doubleMatrix1, doubleMatrix2), (Throwables.DoubleNFunction<Double, RuntimeException>) null, Double.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(N.asList(doubleMatrix1, doubleMatrix2), arr -> arr[0], false, (Class<Double>) null));

            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(N.asList(stringMatrix1, stringMatrix2), (Throwables.BinaryOperator<String, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(N.asList(stringMatrix1, stringMatrix2),
                    (Throwables.Function<String[], String, RuntimeException>) null, false, String.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(N.asList(stringMatrix1, stringMatrix2), (Throwables.Function<String[], String, RuntimeException>) null, String.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(N.asList(stringMatrix1, stringMatrix2), arr -> arr[0], false, (Class<String>) null));

            // Null matrix/function arguments for direct ByteMatrix and generic Matrix binary/ternary zips
            final ByteMatrix bm1 = ByteMatrix.wrap(new byte[][] { { 1, 2 } });
            final ByteMatrix bm2 = ByteMatrix.wrap(new byte[][] { { 3, 4 } });
            final ByteMatrix bm3 = ByteMatrix.wrap(new byte[][] { { 5, 6 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((ByteMatrix) null, bm2, (a, b) -> (byte) (a + b)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(bm1, (ByteMatrix) null, (a, b) -> (byte) (a + b)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(bm1, bm2, (Throwables.ByteBinaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((ByteMatrix) null, bm2, bm3, (a, b, c) -> (byte) (a + b + c)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(bm1, (ByteMatrix) null, bm3, (a, b, c) -> (byte) (a + b + c)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(bm1, bm2, (ByteMatrix) null, (a, b, c) -> (byte) (a + b + c)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(bm1, bm2, bm3, (Throwables.ByteTernaryOperator<RuntimeException>) null));

            final Matrix<String> m1 = Matrix.wrap(new String[][] { { "a", "b" } });
            final Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 1, 2 } });
            final Matrix<Double> m3 = Matrix.wrap(new Double[][] { { 1.0, 2.0 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((Matrix<String>) null, m2, (a, b) -> a + b));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, (Matrix<Integer>) null, (a, b) -> a + b));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (Throwables.BiFunction<String, Integer, String, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((Matrix<String>) null, m2, (a, b) -> a + b, String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, (Matrix<Integer>) null, (a, b) -> a + b, String.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(m1, m2, (Throwables.BiFunction<String, Integer, String, RuntimeException>) null, String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (a, b) -> a + b, null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((Matrix<String>) null, m2, m3, (a, b, c) -> a + b + c.intValue()));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, (Matrix<Integer>) null, m3, (a, b, c) -> a + b + c.intValue()));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (Matrix<Double>) null, (a, b, c) -> a + b + c.intValue()));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(m1, m2, m3, (Throwables.TriFunction<String, Integer, Double, String, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((Matrix<String>) null, m2, m3, (a, b, c) -> a + b + c.intValue(), String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, (Matrix<Integer>) null, m3, (a, b, c) -> a + b + c.intValue(), String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (Matrix<Double>) null, (a, b, c) -> a + b + c.intValue(), String.class));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(m1, m2, m3, (Throwables.TriFunction<String, Integer, Double, String, RuntimeException>) null, String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c.intValue(), null));
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void collectionBinaryOperatorThrowsArrayStoreWhenWidening() {
            final Matrix<Number> a = (Matrix) Matrix.wrap(new Integer[][] { { 1 } });
            final Matrix<Number> b = (Matrix) Matrix.wrap(new Integer[][] { { 2 } });
            final Matrix<Number> c = (Matrix) Matrix.wrap(new Integer[][] { { 3 } });
            assertThrows(ArrayStoreException.class, () -> Matrices.zip(List.of(a, b, c), (x, y) -> Double.valueOf(x.doubleValue() + y.doubleValue())));
        }

        private static final class CallLog {
            final Set<Object> distinctArrays = Collections.newSetFromMap(new IdentityHashMap<>());
            final List<String> contents = new ArrayList<>();

            void record(final Object array, final String content) {
                distinctArrays.add(array);
                contents.add(content);
            }
        }

        private static void assertCallLog(final String label, final CallLog log, final boolean shared, final List<String> expectedContents) {
            assertEquals(expectedContents, log.contents, label + " visits cells in row-major order with every input's value");
            assertEquals(shared ? 1 : expectedContents.size(), log.distinctArrays.size(),
                    label + (shared ? " reuses one array" : " gets a fresh array per cell"));
        }

        private static void assertParallelMatchesSequential(final String label, final Supplier<Object> fold) {
            assertEquals(underParallelMode(ParallelMode.FORCE_OFF, fold), underParallelMode(ParallelMode.FORCE_ON, fold), label);
        }

        private static Integer orderedByteHash(final byte... values) {
            int hash = 17;

            for (final byte value : values) {
                hash = hash * 31 + value;
            }

            return hash;
        }

        private static Long orderedIntHash(final int... values) {
            long hash = 17;

            for (final int value : values) {
                hash = hash * 1_000_003 + value;
            }

            return hash;
        }

        private static Long orderedLongHash(final long... values) {
            long hash = 17;

            for (final long value : values) {
                hash = hash * 1_000_003 + value;
            }

            return hash;
        }

        private static Double orderedDoubleHash(final double... values) {
            double hash = 0.1;

            for (final double value : values) {
                hash = hash * 0.75 + value;
            }

            return hash;
        }

        private static Long orderedBoxedHash(final Integer[] values) {
            long hash = 17;

            for (final Integer value : values) {
                hash = hash * 1_000_003 + value;
            }

            return hash;
        }

        @Test
        public void arrayCallbackZipsVisitRowMajorAndHonourTheSharingFlag() {
            final IntMatrix base = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final List<IntMatrix> ints = List.of(base, base.map(x -> x * 10), base.map(x -> -x));
            final List<String> expectedContents = new ArrayList<>();

            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 3; j++) {
                    final int v = base.get(i, j);
                    expectedContents.add(v + "," + v * 10 + "," + -v);
                }
            }

            final IntMatrix expectedSums = base.map(x -> x * 10);
            final List<ByteMatrix> bytes = List.of(ints.get(0).mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x),
                    ints.get(1).mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x), ints.get(2).mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x));
            final List<LongMatrix> longs = List.of(ints.get(0).toLongMatrix(), ints.get(1).toLongMatrix(), ints.get(2).toLongMatrix());
            final List<DoubleMatrix> doubles = List.of(ints.get(0).toDoubleMatrix(), ints.get(1).toDoubleMatrix(), ints.get(2).toDoubleMatrix());

            for (final boolean shared : new boolean[] { false, true }) {
                final String mode = shared ? " shared" : " unshared";

                final CallLog byteToInt = new CallLog();
                assertEquals(expectedSums, Matrices.zipToInt(bytes, arr -> {
                    byteToInt.record(arr, arr[0] + "," + arr[1] + "," + arr[2]);
                    return arr[0] + arr[1] + arr[2];
                }, shared), "byte->int" + mode);
                assertCallLog("byte->int" + mode, byteToInt, shared, expectedContents);

                final CallLog byteToObj = new CallLog();
                assertEquals(expectedSums.boxed(), Matrices.zipToObj(bytes, arr -> {
                    byteToObj.record(arr, arr[0] + "," + arr[1] + "," + arr[2]);
                    return arr[0] + arr[1] + arr[2];
                }, shared, Integer.class), "byte->obj" + mode);
                assertCallLog("byte->obj" + mode, byteToObj, shared, expectedContents);

                final CallLog intToLong = new CallLog();
                assertEquals(expectedSums.toLongMatrix(), Matrices.zipToLong(ints, arr -> {
                    intToLong.record(arr, arr[0] + "," + arr[1] + "," + arr[2]);
                    return (long) arr[0] + arr[1] + arr[2];
                }, shared), "int->long" + mode);
                assertCallLog("int->long" + mode, intToLong, shared, expectedContents);

                final CallLog intToDouble = new CallLog();
                assertEquals(expectedSums.toDoubleMatrix(), Matrices.zipToDouble(ints, arr -> {
                    intToDouble.record(arr, arr[0] + "," + arr[1] + "," + arr[2]);
                    return (double) arr[0] + arr[1] + arr[2];
                }, shared), "int->double" + mode);
                assertCallLog("int->double" + mode, intToDouble, shared, expectedContents);

                final CallLog intToObj = new CallLog();
                assertEquals(expectedSums.boxed(), Matrices.zipToObj(ints, arr -> {
                    intToObj.record(arr, arr[0] + "," + arr[1] + "," + arr[2]);
                    return arr[0] + arr[1] + arr[2];
                }, shared, Integer.class), "int->obj" + mode);
                assertCallLog("int->obj" + mode, intToObj, shared, expectedContents);

                final CallLog longToDouble = new CallLog();
                assertEquals(expectedSums.toDoubleMatrix(), Matrices.zipToDouble(longs, arr -> {
                    longToDouble.record(arr, arr[0] + "," + arr[1] + "," + arr[2]);
                    return (double) (arr[0] + arr[1] + arr[2]);
                }, shared), "long->double" + mode);
                assertCallLog("long->double" + mode, longToDouble, shared, expectedContents);

                final CallLog longToObj = new CallLog();
                assertEquals(expectedSums.toLongMatrix().boxed(), Matrices.zipToObj(longs, arr -> {
                    longToObj.record(arr, arr[0] + "," + arr[1] + "," + arr[2]);
                    return arr[0] + arr[1] + arr[2];
                }, shared, Long.class), "long->obj" + mode);
                assertCallLog("long->obj" + mode, longToObj, shared, expectedContents);

                final CallLog doubleToObj = new CallLog();
                assertEquals(expectedSums.toDoubleMatrix().boxed(), Matrices.zipToObj(doubles, arr -> {
                    doubleToObj.record(arr, (int) arr[0] + "," + (int) arr[1] + "," + (int) arr[2]);
                    return arr[0] + arr[1] + arr[2];
                }, shared, Double.class), "double->obj" + mode);
                assertCallLog("double->obj" + mode, doubleToObj, shared, expectedContents);
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void genericArrayCallbackZipKeepsCallbackTypeWithInputsOfDifferentRowTypes() {
            // A legacy covariant Matrix<Number> keeps Integer[] / Double[] rows; the hoisted row buffer must accept both.
            final Matrix<Number> integers = new Matrix<>(new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Number> doubles = new Matrix<>(new Double[][] { { 0.5, 1.5 }, { 2.5, 3.5 } });
            final List<Matrix<Number>> inputs = List.of(integers, doubles);

            for (final boolean shared : new boolean[] { false, true }) {
                final CallLog log = new CallLog();
                final Matrix<String> zipped = Matrices.zip(inputs, arr -> {
                    assertSame(Number[].class, arr.getClass());
                    log.record(arr, arr[0] + "+" + arr[1]);
                    return arr[0] + "+" + arr[1];
                }, shared, Number.class, String.class);

                assertEquals(Matrix.wrap(String.class, new String[][] { { "1+0.5", "2+1.5" }, { "3+2.5", "4+3.5" } }), zipped);
                assertCallLog("generic" + (shared ? " shared" : " unshared"), log, shared, List.of("1+0.5", "2+1.5", "3+2.5", "4+3.5"));
            }
        }

        @Test
        public void collectionZipFoldOfManySmallMatricesStillRunsOnSeveralThreadsUnderAuto() {
            assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED && Runtime.getRuntime().availableProcessors() > 1, "needs parallel streams and two processors");

            final Random random = new Random(99);
            final List<ByteMatrix> byteInputs = new ArrayList<>();
            final List<LongMatrix> longInputs = new ArrayList<>();

            for (int k = 0; k < 128; k++) {
                byteInputs.add(ByteMatrix.random(1, 64, random));
                longInputs.add(LongMatrix.random(1, 64, random));
            }

            assertTrue(underParallelMode(ParallelMode.AUTO, () -> Matrices.shouldRunInParallel(byteInputs.get(0), 64L * 128)),
                    "the fold must qualify for AUTO parallelism");

            for (final boolean bytes : new boolean[] { true, false }) {
                final Set<Thread> threads = ConcurrentHashMap.newKeySet();
                final CountDownLatch secondThread = new CountDownLatch(2);
                final AtomicBoolean gaveUp = new AtomicBoolean();

                final Runnable waitForSecondThread = () -> {
                    if (threads.add(Thread.currentThread())) {
                        secondThread.countDown();
                    }

                    if (secondThread.getCount() > 0 && !gaveUp.get()) {
                        try {
                            if (!secondThread.await(5, TimeUnit.SECONDS)) {
                                gaveUp.set(true);
                            }
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                            gaveUp.set(true);
                        }
                    }
                };

                if (bytes) {
                    final ByteMatrix parallel = underParallelMode(ParallelMode.AUTO, () -> Matrices.zip(byteInputs, (x, y) -> {
                        waitForSecondThread.run();
                        return (byte) (x ^ y);
                    }));
                    assertEquals(underParallelMode(ParallelMode.FORCE_OFF, () -> Matrices.zip(byteInputs, (x, y) -> (byte) (x ^ y))), parallel);
                } else {
                    final LongMatrix parallel = underParallelMode(ParallelMode.AUTO, () -> Matrices.zip(longInputs, (x, y) -> {
                        waitForSecondThread.run();
                        return x ^ y;
                    }));
                    assertEquals(underParallelMode(ParallelMode.FORCE_OFF, () -> Matrices.zip(longInputs, (x, y) -> x ^ y)), parallel);
                }

                assertTrue(threads.size() >= 2, (bytes ? "byte" : "long") + " fold ran on " + threads.size() + " thread(s)");
            }
        }

        @Test
        public void parallelCollectionFoldsMatchSequentialLeftFoldAboveAndBelowHoistLimit() {
            final Random random = new Random(2026);

            for (final int count : new int[] { 3, 17, Matrices.MAX_HOISTED_FOLD_INPUTS + 7 }) {
                for (final int[] shape : new int[][] { { 3, 400 }, { 300, 5 } }) {
                    final String label = count + " x (" + shape[0] + "x" + shape[1] + ") ";
                    final List<ByteMatrix> bytes = new ArrayList<>();
                    final List<IntMatrix> ints = new ArrayList<>();
                    final List<LongMatrix> longs = new ArrayList<>();
                    final List<DoubleMatrix> doubles = new ArrayList<>();
                    final List<Matrix<Integer>> boxed = new ArrayList<>();

                    for (int k = 0; k < count; k++) {
                        final IntMatrix im = IntMatrix.random(shape[0], shape[1], random);
                        bytes.add(ByteMatrix.random(shape[0], shape[1], random));
                        ints.add(im);
                        longs.add(im.toLongMatrix());
                        doubles.add(DoubleMatrix.random(shape[0], shape[1], random));
                        boxed.add(im.boxed());
                    }

                    // The five binary folds.
                    assertParallelMatchesSequential(label + "byte zip", () -> Matrices.zip(bytes, (x, y) -> (byte) (x * 31 + y)));
                    assertParallelMatchesSequential(label + "int zip", () -> Matrices.zip(ints, (x, y) -> x * 31 + y));
                    assertParallelMatchesSequential(label + "long zip", () -> Matrices.zip(longs, (x, y) -> x * 31 + y));
                    assertParallelMatchesSequential(label + "double zip", () -> Matrices.zip(doubles, (x, y) -> x * 0.75 + y));
                    assertParallelMatchesSequential(label + "Integer zip", () -> Matrices.zip(boxed, (x, y) -> x * 31 + y));

                    // The nine N-function folds.
                    assertParallelMatchesSequential(label + "byte zipToInt", () -> Matrices.zipToInt(bytes, ZipTests::orderedByteHash, false));
                    assertParallelMatchesSequential(label + "byte zipToObj", () -> Matrices.zipToObj(bytes, ZipTests::orderedByteHash, false, Integer.class));
                    assertParallelMatchesSequential(label + "int zipToLong", () -> Matrices.zipToLong(ints, ZipTests::orderedIntHash, false));
                    assertParallelMatchesSequential(label + "int zipToDouble", () -> Matrices.zipToDouble(ints, v -> orderedIntHash(v).doubleValue(), false));
                    assertParallelMatchesSequential(label + "int zipToObj", () -> Matrices.zipToObj(ints, ZipTests::orderedIntHash, false, Long.class));
                    assertParallelMatchesSequential(label + "long zipToDouble",
                            () -> Matrices.zipToDouble(longs, v -> orderedLongHash(v).doubleValue(), false));
                    assertParallelMatchesSequential(label + "long zipToObj", () -> Matrices.zipToObj(longs, ZipTests::orderedLongHash, false, Long.class));
                    assertParallelMatchesSequential(label + "double zipToObj",
                            () -> Matrices.zipToObj(doubles, ZipTests::orderedDoubleHash, false, Double.class));
                    assertParallelMatchesSequential(label + "Integer[] zip",
                            () -> Matrices.zip(boxed, ZipTests::orderedBoxedHash, false, Integer.class, Long.class));
                }
            }

            // The out-of-memory report's shape: one 1 x 64 matrix repeated, far above the hoist limit.
            final List<ByteMatrix> repeated = Collections.nCopies(20_000, ByteMatrix.random(1, 64, random));
            assertParallelMatchesSequential("repeated byte zip", () -> Matrices.zip(repeated, (x, y) -> (byte) (x * 31 + y)));
            assertParallelMatchesSequential("repeated byte zipToInt", () -> Matrices.zipToInt(repeated, ZipTests::orderedByteHash));
        }

        @Test
        public void parallelCollectionFoldsAllocateNoPerInputRowBufferAboveHoistLimit() {
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();
            assumeTrue(threads != null, "needs per-thread allocation counters");

            final int count = 10_000;
            assertTrue(count > Matrices.MAX_HOISTED_FOLD_INPUTS);
            final int taskCount = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;
            final int width = 2 * taskCount;
            final Random random = new Random(7);
            final List<ByteMatrix> bytes = Collections.nCopies(count, ByteMatrix.random(1, width, random));
            final List<IntMatrix> ints = Collections.nCopies(count, IntMatrix.random(1, width, random).map(v -> v & 0x3f));
            final List<LongMatrix> longs = Collections.nCopies(count, LongMatrix.random(1, width, random));
            final List<DoubleMatrix> doubles = Collections.nCopies(count, DoubleMatrix.random(1, width, random));
            final List<Matrix<Integer>> boxed = Collections.nCopies(count, ints.get(0).boxed());

            bytes.toArray(new ByteMatrix[0]); // warm up
            final long refs = allocatedBytes(threads, () -> bytes.toArray(new ByteMatrix[0]));
            assertTrue(refs >= 4L * count, "reference array smaller than expected: " + refs);
            final long byteArr = allocatedBytes(threads, () -> new byte[count].hashCode());
            final long intArr = allocatedBytes(threads, () -> new int[count].hashCode());
            final long longArr = allocatedBytes(threads, () -> new long[count].hashCode());
            final long doubleArr = allocatedBytes(threads, () -> new double[count].hashCode());
            final long integerArr = allocatedBytes(threads, () -> new Integer[count].hashCode());

            final Double constant = 1.0;

            final Object[][] cases = { { "byte zip", (Runnable) () -> Matrices.zip(bytes, (x, y) -> (byte) (x ^ y)), 0L, 1 },
                    { "int zip", (Runnable) () -> Matrices.zip(ints, (x, y) -> x ^ y), 0L, 4 },
                    { "long zip", (Runnable) () -> Matrices.zip(longs, (x, y) -> x ^ y), 0L, 8 },
                    { "double zip", (Runnable) () -> Matrices.zip(doubles, (x, y) -> x + y), 0L, 8 },
                    { "Integer zip", (Runnable) () -> Matrices.zip(boxed, (x, y) -> x ^ y), 0L, 4 },
                    { "byte zipToInt", (Runnable) () -> Matrices.zipToInt(bytes, v -> v[0] & 0x3f, false), width * byteArr, 4 },
                    { "byte zipToObj", (Runnable) () -> Matrices.zipToObj(bytes, v -> v[0], false, Byte.class), width * byteArr, 4 },
                    { "int zipToLong", (Runnable) () -> Matrices.zipToLong(ints, v -> (long) v[0], false), width * intArr, 8 },
                    { "int zipToDouble", (Runnable) () -> Matrices.zipToDouble(ints, v -> constant, false), width * intArr, 8 },
                    { "int zipToObj", (Runnable) () -> Matrices.zipToObj(ints, v -> v[0], false, Integer.class), width * intArr, 4 },
                    { "long zipToDouble", (Runnable) () -> Matrices.zipToDouble(longs, v -> constant, false), width * longArr, 8 },
                    { "long zipToObj", (Runnable) () -> Matrices.zipToObj(longs, v -> (int) (v[0] & 0x3f), false, Integer.class), width * longArr, 4 },
                    { "double zipToObj", (Runnable) () -> Matrices.zipToObj(doubles, v -> v.length & 0x3f, false, Integer.class), width * doubleArr, 4 },
                    { "Integer[] zip", (Runnable) () -> Matrices.zip(boxed, v -> v[0], false, Integer.class, Integer.class), width * integerArr, 4 } };

            for (final Object[] c : cases) {
                final String label = (String) c[0];
                final Runnable fold = (Runnable) c[1];
                final long callbackBytes = (Long) c[2];
                final long resultRowBytes = (long) width * (Integer) c[3];
                final Runnable sequential = () -> Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, fold::run);
                final Runnable forcedParallel = () -> Matrices.runWithParallelMode(ParallelMode.FORCE_ON, fold::run);
                sequential.run(); // warm up
                forcedParallel.run();
                final long sequentialBytes = allocatedBytes(threads, sequential);
                final long parallelBytes = allocatedByAllThreads(threads, forcedParallel);

                final long expectedSequential = 2 * refs + callbackBytes + resultRowBytes;
                assertTrue(sequentialBytes > expectedSequential - refs / 4 && sequentialBytes < expectedSequential + refs / 2,
                        label + ": sequential allocated " + sequentialBytes + " bytes, expected about " + expectedSequential
                                + " (snapshot + one hoisted row buffer + callback arrays; one reference array = " + refs + ")");
                assertTrue(parallelBytes < sequentialBytes + taskCount * refs / 2, label + ": parallel allocated " + parallelBytes + " bytes vs sequential "
                        + sequentialBytes + "; a parallel task must not hoist a row buffer above the limit (one reference array = " + refs + ")");
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        public void fiveArgZipValidatesInputElementTypeDimensionBeforeTargetElementTypeAndSkipsEmptyIntermediateAllocation() {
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

            // Empty matrices must not allocate a callback buffer and must preserve degenerate shapes.
            final List<Matrix<String>> manyZeroByThree = Collections.nCopies(50_000, Matrix.empty(String.class, 3));
            final Matrix<Integer> zippedEmpty = Matrices.zip(manyZeroByThree, arr -> arr.length, false, String.class, Integer.class);
            assertEquals(0, zippedEmpty.rowCount());
            assertEquals(3, zippedEmpty.columnCount());
            assertEquals(Integer.class, zippedEmpty.elementType());

            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            if (threads != null) {
                manyZeroByThree.toArray(new Matrix[0]); // warm up
                final long refs = allocatedBytes(threads, () -> manyZeroByThree.toArray(new Matrix[0]));
                final long zipBytes = allocatedBytes(threads, () -> Matrices.zip(manyZeroByThree, arr -> arr.length, false, String.class, Integer.class));
                assertTrue(zipBytes < refs + refs / 2,
                        "empty 5-arg zip allocated " + zipBytes + " bytes; the snapshot alone is " + refs + ", so a second reference array was allocated");
            }

            // Unshared Object.class inputElementType allocates distinct Object[] per cell in sequential and parallel modes.
            final Matrix<Object> o1 = Matrix.wrap(Object.class, new Object[][] { { "a", "b" }, { "c", "d" } });
            final Matrix<Object> o2 = Matrix.wrap(Object.class, new Object[][] { { 1, 2 }, { 3, 4 } });
            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                final Set<Object[]> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                final Matrix<String> out = underParallelMode(mode, () -> Matrices.zip(List.of(o1, o2), arr -> {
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
        public void checkThirdShapeForZipCitesParamCWhenNull() throws Exception {
            final Method checkThird = Matrices.class.getDeclaredMethod("checkThirdShapeForZip", AbstractMatrix.class, AbstractMatrix.class);
            checkThird.setAccessible(true);
            final IntMatrix a = IntMatrix.wrap(new int[][] { { 1 } });
            final InvocationTargetException wrapped = assertThrows(InvocationTargetException.class, () -> checkThird.invoke(null, a, null));
            assertTrue(wrapped.getCause() instanceof IllegalArgumentException);
            assertTrue(wrapped.getCause().getMessage().contains("'" + cs.c + "'"), wrapped.getCause().getMessage());
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void fiveArgZipNamesOffendingInputOrDimensionLimitForOverDeepInputElementType() {
            final Class<?> dims255 = Array.newInstance(Integer.class, new int[255]).getClass();
            final Collection inputs = List.of(Matrix.wrap(new Integer[][] { { 1 } }), Matrix.wrap(new Integer[][] { { 2 } }));

            // Non-empty inputs: the assignability check names the first input.
            final IllegalArgumentException named = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(inputs, (Throwables.Function) v -> v, false, dims255, Object.class));
            assertTrue(named.getMessage() != null && named.getMessage().contains("coll[0]"), named.getMessage());

            // Empty inputs constrain no element type, so the dimension check reports it, with a message.
            final Collection empties = List.of(Matrix.empty(Integer.class).resize(0, 3), Matrix.empty(Integer.class).resize(0, 3));
            final IllegalArgumentException dims = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(empties, (Throwables.Function) v -> v, false, dims255, null));
            assertTrue(dims.getMessage() != null && dims.getMessage().contains("255"), dims.getMessage());
        }

        @Test
        public void sequentialCollectionFoldsAboveHoistLimitMatchNaiveFoldOnWideShapes() {
            final int count = Matrices.MAX_HOISTED_FOLD_INPUTS + 76;
            final Random random = new Random(31);
            final List<IntMatrix> ints = new ArrayList<>();

            for (int k = 0; k < count; k++) {
                ints.add(IntMatrix.random(3, 40, random));
            }

            final IntMatrix folded = underParallelMode(ParallelMode.FORCE_OFF, () -> Matrices.zip(ints, (x, y) -> x * 31 + y));
            final LongMatrix hashed = underParallelMode(ParallelMode.FORCE_OFF, () -> Matrices.zipToLong(ints, v -> {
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
        public void heterogeneousNumberCollectionZipAndCovariantReturnTypes() {
            final Matrix<Integer> mInts = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Double> mDoubles = Matrix.wrap(Double.class, new Double[][] { { 0.5, 1.5 }, { 2.5, 3.5 } });
            final List<Matrix<? extends Number>> numMatrices = List.of(mInts, mDoubles);
            final Matrix<Double> zipped = Matrices.zip(numMatrices, arr -> arr[0].doubleValue() + arr[1].doubleValue(), true, Number.class, Double.class);
            assertEquals(Double.valueOf(1.5), zipped.get(0, 0));
            assertEquals(Double.valueOf(7.5), zipped.get(1, 1));
            final Matrix<Number> zippedAsNum = Matrices.zip(numMatrices, (a, b) -> Double.valueOf(a.doubleValue() + b.doubleValue()), Number.class);
            assertEquals(Double.valueOf(7.5), zippedAsNum.get(1, 1));
        }

        @Test
        public void zipToLongParallelThreadConfinedReuseAndWildcardCollection() {
            // Thread-confined reuse in parallel: zero concurrent aliasing and bounded array allocations (< total cells).
            final IntMatrix a = IntMatrix.random(16, 64, new Random(101));
            final IntMatrix b = IntMatrix.random(16, 64, new Random(202));
            final ConcurrentHashMap<int[], AtomicBoolean> inUse = new ConcurrentHashMap<>();
            final ConcurrentHashMap<int[], Thread> owners = new ConcurrentHashMap<>();

            // Also verifies Collection<? extends IntMatrix> wildcard compatibility.
            final Collection<? extends IntMatrix> wildcardInts = List.of(a, b);
            final LongMatrix zippedShared = underParallelMode(ParallelMode.FORCE_ON, () -> Matrices.zipToLong(wildcardInts, arr -> {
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
            final LongMatrix zippedUnshared = underParallelMode(ParallelMode.FORCE_ON, () -> Matrices.zipToLong(wildcardInts, arr -> {
                assertTrue(distinctUnshared.add(arr));
                return (long) arr[0] + arr[1];
            }, false));
            assertEquals(zippedShared, zippedUnshared);
            assertEquals(16 * 64, distinctUnshared.size());
        }
    }

    @Nested
    class ZipToIntTests {

        @Test
        public void zipsByteMatricesToIntForTwoThreeAndCollectionInputs() throws Exception {
            assertEquals(IntMatrix.wrap(new int[][] { { 5, 12 }, { 21, 32 } }), Matrices.zipToInt(byteMatrix1, byteMatrix2, (a, b) -> a * b));
            assertEquals(IntMatrix.wrap(new int[][] { { 15, 18 }, { 21, 24 } }),
                    Matrices.zipToInt(byteMatrix1, byteMatrix2, byteMatrix3, (a, b, c) -> a + b + c));

            final List<ByteMatrix> matrices = N.asList(byteMatrix1, byteMatrix2, byteMatrix3);
            assertEquals(15, Matrices.zipToInt(matrices, arr -> ByteStream.of(arr).mapToInt(b -> b).sum()).get(0, 0));
            assertEquals(9, Matrices.zipToInt(matrices, arr -> ByteStream.of(arr).mapToInt(b -> b).max().orElse(0), true).get(0, 0));
            assertEquals(5, Matrices.zipToInt(List.of(byteMatrix1, byteMatrix2), arr -> arr[0] * arr[1], false).get(0, 0));
        }

        @Test
        public void byteCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } });
            final var second = ByteMatrix.wrap(new byte[][] { { (byte) 5, (byte) 6 }, { (byte) 7, (byte) 8 } });
            final var owners = new ConcurrentHashMap<byte[], Thread>();
            final var freshArrays = ConcurrentHashMap.<byte[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToInt(List.of(first, second), (byte[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return values[0] + values[1];
            }, true);
            assertEquals(IntMatrix.wrap(new int[][] { { 6, 8 }, { 10, 12 } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToInt(List.of(first, second), (byte[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return values[0] + values[1];
            }, false);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } }), first);
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 5, (byte) 6 }, { (byte) 7, (byte) 8 } }), second);
        }

        @Test
        public void nullZipFunctionResultThrowsNullPointerExceptionOnUnboxing() {
            final ByteMatrix byteA = ByteMatrix.wrap(new byte[][] { { 1 } });
            final ByteMatrix byteB = ByteMatrix.wrap(new byte[][] { { 2 } });
            assertThrows(NullPointerException.class, () -> Matrices.zipToInt(byteA, byteB, (x, y) -> (Integer) null));

            final IntMatrix intA = IntMatrix.wrap(new int[][] { { 1 } });
            final IntMatrix intB = IntMatrix.wrap(new int[][] { { 2 } });
            assertThrows(NullPointerException.class, () -> Matrices.zipToLong(intA, intB, (x, y) -> (Long) null));
            assertThrows(NullPointerException.class, () -> Matrices.zipToDouble(intA, intB, (x, y) -> (Double) null));

            final LongMatrix longA = LongMatrix.wrap(new long[][] { { 1L } });
            final LongMatrix longB = LongMatrix.wrap(new long[][] { { 2L } });
            assertThrows(NullPointerException.class, () -> Matrices.zipToDouble(longA, longB, (x, y) -> (Double) null));
        }
    }

    @Nested
    class ZipToObjTests {

        @Test
        public void zipsPrimitiveCollectionsToObjectMatricesWithAndWithoutArraySharing() throws Exception {
            // ByteMatrix
            assertEquals(Integer.valueOf(6), Matrices.zipToObj(List.of(byteMatrix1, byteMatrix2), arr -> arr[0] + arr[1], Integer.class).get(0, 0));
            assertEquals("[1, 5]", Matrices.zipToObj(List.of(byteMatrix1, byteMatrix2), arr -> N.toString(arr), true, String.class).get(0, 0));

            // IntMatrix
            assertEquals(3.0, Matrices.zipToObj(List.of(intMatrix1, intMatrix2), arr -> IntStream.of(arr).average().orElse(0.0), Double.class).get(0, 0));
            assertEquals("1-5", Matrices.zipToObj(List.of(intMatrix1, intMatrix2), arr -> arr[0] + "-" + arr[1], true, String.class).get(0, 0));

            // LongMatrix
            assertEquals(
                    "1,5", Matrices
                            .zipToObj(List.of(longMatrix1, longMatrix2), arr -> LongStream.of(arr).mapToObj(String::valueOf).collect(Collectors.joining(",")),
                                    String.class)
                            .get(0, 0));
            assertEquals(Long.valueOf(4L), Matrices.zipToObj(List.of(longMatrix2, longMatrix1), arr -> arr[0] - arr[1], true, Long.class).get(0, 0));

            // DoubleMatrix
            assertTrue(Matrices.zipToObj(List.of(doubleMatrix1, doubleMatrix2), arr -> arr[0] < arr[1], Boolean.class).get(0, 0));
            assertEquals(5.0, Matrices.zipToObj(List.of(doubleMatrix2, doubleMatrix1), arr -> arr[0] / arr[1], true, Double.class).get(0, 0), 0.0001);
        }

        @Test
        public void byteCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } });
            final var second = ByteMatrix.wrap(new byte[][] { { (byte) 5, (byte) 6 }, { (byte) 7, (byte) 8 } });
            final var owners = new ConcurrentHashMap<byte[], Thread>();
            final var freshArrays = ConcurrentHashMap.<byte[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToObj(List.of(first, second), (byte[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return values[0] + values[1];
            }, true, Integer.class);
            assertEquals(Matrix.wrap(new Integer[][] { { 6, 8 }, { 10, 12 } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToObj(List.of(first, second), (byte[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return values[0] + values[1];
            }, false, Integer.class);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } }), first);
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 5, (byte) 6 }, { (byte) 7, (byte) 8 } }), second);
        }

        @Test
        public void intCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var second = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<int[], Thread>();
            final var freshArrays = ConcurrentHashMap.<int[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToObj(List.of(first, second), (int[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return values[0] + values[1];
            }, true, Integer.class);
            assertEquals(Matrix.wrap(new Integer[][] { { 6, 8 }, { 10, 12 } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToObj(List.of(first, second), (int[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return values[0] + values[1];
            }, false, Integer.class);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), first);
            assertEquals(IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), second);
        }

        @Test
        public void longCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var second = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            final var owners = new ConcurrentHashMap<long[], Thread>();
            final var freshArrays = ConcurrentHashMap.<long[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToObj(List.of(first, second), (long[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return values[0] + values[1];
            }, true, Long.class);
            assertEquals(Matrix.wrap(new Long[][] { { 6L, 8L }, { 10L, 12L } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToObj(List.of(first, second), (long[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return values[0] + values[1];
            }, false, Long.class);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), first);
            assertEquals(LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } }), second);
        }

        @Test
        public void doubleCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d }, { 3.0d, 4.0d } });
            final var second = DoubleMatrix.wrap(new double[][] { { 5.0d, 6.0d }, { 7.0d, 8.0d } });
            final var owners = new ConcurrentHashMap<double[], Thread>();
            final var freshArrays = ConcurrentHashMap.<double[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToObj(List.of(first, second), (double[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return values[0] + values[1];
            }, true, Double.class);
            assertEquals(Matrix.wrap(new Double[][] { { 6.0d, 8.0d }, { 10.0d, 12.0d } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToObj(List.of(first, second), (double[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return values[0] + values[1];
            }, false, Double.class);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d }, { 3.0d, 4.0d } }), first);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 5.0d, 6.0d }, { 7.0d, 8.0d } }), second);
        }

        @Test
        public void voidTargetElementTypeThrowsIaeWithExplicitMessage() {
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> intMatrix1.mapToObj(x -> null, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList(byteMatrix1, byteMatrix2), arr -> null, void.class))
                            .getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList(intMatrix1, intMatrix2), arr -> null, false, void.class))
                            .getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList(longMatrix1, longMatrix2), arr -> null, void.class))
                            .getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(Arrays.asList(doubleMatrix1, doubleMatrix2), arr -> null, true, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(stringMatrix1, stringMatrix2, (a, b) -> null, void.class)).getMessage());
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(stringMatrix1, stringMatrix2, stringMatrix3, (a, b, c) -> null, void.class))
                            .getMessage());
        }
    }

    @Nested
    class ZipToLongTests {

        @Test
        public void zipsIntMatricesToLongForTwoThreeAndCollectionInputs() throws Exception {
            assertEquals(LongMatrix.wrap(new long[][] { { 5L, 12L }, { 21L, 32L } }), Matrices.zipToLong(intMatrix1, intMatrix2, (a, b) -> (long) a * b));
            assertEquals(LongMatrix.wrap(new long[][] { { 15L, 18L }, { 21L, 24L } }),
                    Matrices.zipToLong(intMatrix1, intMatrix2, intMatrix3, (a, b, c) -> (long) (a + b + c)));

            assertEquals(6L, Matrices.zipToLong(List.of(intMatrix1, intMatrix2), arr -> (long) IntStream.of(arr).sum()).get(0, 0));
            assertEquals(5L, Matrices.zipToLong(List.of(intMatrix1, intMatrix2), arr -> (long) arr[0] * arr[1], false).get(0, 0));
            assertEquals(
                    5L, Matrices
                            .zipToLong(List.of(IntMatrix.wrap(new int[][] { { 10, 20 } }), IntMatrix.wrap(new int[][] { { 2, 4 } })),
                                    arr -> (long) arr[0] / arr[1], true)
                            .get(0, 1));
        }

        @Test
        public void firstColumnOfEveryRowRefillsAllZipArguments() {
            final IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 }, { 5, 6, 7, 8 } });
            final IntMatrix b = IntMatrix.wrap(new int[][] { { 10, 20, 30, 40 }, { 50, 60, 70, 80 } });
            for (final boolean share : new boolean[] { true, false }) {
                final LongMatrix result = Matrices.zipToLong(List.of(a, b), values -> {
                    final long sum = values[0] + values[1];
                    values[0] = values[1] = -1;
                    return sum;
                }, share);
                assertArrayEquals(new long[] { 11, 22, 33, 44 }, result.rowView(0));
                assertArrayEquals(new long[] { 55, 66, 77, 88 }, result.rowView(1));
            }
        }

        @Test
        public void thirdMatrixShapeMismatchReportsThird() {
            final IntMatrix wrongShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            final IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToLong(intMatrix1, intMatrix2, wrongShape, (a, b, c) -> (long) (a + b + c)));
            assertTrue(ex.getMessage().contains("third"), "Expected message to mention third, got: " + ex.getMessage());
        }

        @Test
        public void intCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var second = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<int[], Thread>();
            final var freshArrays = ConcurrentHashMap.<int[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToLong(List.of(first, second), (int[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return (long) values[0] + values[1];
            }, true);
            assertEquals(LongMatrix.wrap(new long[][] { { 6L, 8L }, { 10L, 12L } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToLong(List.of(first, second), (int[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return (long) values[0] + values[1];
            }, false);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), first);
            assertEquals(IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), second);
        }

        @Test
        public void arrayCallbackZipsStopAtFirstFailingCellInRowMajorOrder() {
            final IntMatrix base = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final List<IntMatrix> ints = List.of(base, base);
            final List<Integer> visited = new ArrayList<>();

            final IllegalStateException failure = assertThrows(IllegalStateException.class, () -> Matrices.zipToLong(ints, arr -> {
                visited.add(arr[0]);

                if (arr[0] == 4) {
                    throw new IllegalStateException("cell 4");
                }

                return (long) arr[0];
            }));

            assertEquals("cell 4", failure.getMessage());
            assertEquals(List.of(1, 2, 3, 4), visited);
            assertThrows(NullPointerException.class, () -> Matrices.zipToDouble(ints, arr -> arr[0] == 5 ? null : 1.0, false));
        }
    }

    @Nested
    class ZipToDoubleTests {

        @Test
        public void zipsIntAndLongMatricesToDoubleForTwoThreeAndCollectionInputs() throws Exception {
            // IntMatrix -> DoubleMatrix
            assertEquals(0.2, Matrices.zipToDouble(intMatrix1, intMatrix2, (a, b) -> (double) a / b).get(0, 0), 0.001);
            assertEquals(0.666, Matrices.zipToDouble(intMatrix1, intMatrix2, intMatrix3, (a, b, c) -> (double) (a + b) / c).get(0, 0), 0.001);
            assertEquals(3.0, Matrices.zipToDouble(List.of(intMatrix1, intMatrix2), arr -> IntStream.of(arr).average().orElse(0.0)).get(0, 0));
            assertEquals(5.0, Matrices.zipToDouble(List.of(intMatrix1, intMatrix2), arr -> (double) (arr[0] * arr[1]), false).get(0, 0), 0.001);
            assertEquals(55.0, Matrices.zipToDouble(
                    List.of(IntMatrix.wrap(new int[][] { { 100, 200 } }), IntMatrix.wrap(new int[][] { { 10, 20 } }), IntMatrix.wrap(new int[][] { { 2, 4 } })),
                    arr -> (double) (arr[0] + arr[1]) / arr[2], true).get(0, 1), 0.0001);

            // LongMatrix -> DoubleMatrix
            assertEquals(0.2, Matrices.zipToDouble(longMatrix1, longMatrix2, (a, b) -> (double) a / b).get(0, 0), 0.001);
            assertEquals(Math.sqrt(45), Matrices.zipToDouble(longMatrix1, longMatrix2, longMatrix3, (a, b, c) -> Math.sqrt(a * b * c)).get(0, 0), 0.001);
            assertEquals(3.0, Matrices.zipToDouble(List.of(longMatrix1, longMatrix2), arr -> LongStream.of(arr).average().orElse(0.0)).get(0, 0));
            assertEquals(5.0, Matrices.zipToDouble(List.of(longMatrix1, longMatrix2), arr -> (double) (arr[0] * arr[1]), false).get(0, 0), 0.001);
            assertEquals(30.0, Matrices.zipToDouble(List.of(LongMatrix.wrap(new long[][] { { 50L, 100L } }), LongMatrix.wrap(new long[][] { { 10L, 20L } }),
                    LongMatrix.wrap(new long[][] { { 2L, 4L } })), arr -> (double) (arr[0] + arr[1]) / arr[2], true).get(0, 1), 0.0001);
        }

        @Test
        public void intCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var second = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<int[], Thread>();
            final var freshArrays = ConcurrentHashMap.<int[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToDouble(List.of(first, second), (int[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return (double) values[0] + values[1];
            }, true);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 6.0d, 8.0d }, { 10.0d, 12.0d } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToDouble(List.of(first, second), (int[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return (double) values[0] + values[1];
            }, false);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), first);
            assertEquals(IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), second);
        }

        @Test
        public void longCollectionDoesNotShareArraysAcrossParallelThreads() {
            final var first = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var second = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            final var owners = new ConcurrentHashMap<long[], Thread>();
            final var freshArrays = ConcurrentHashMap.<long[]> newKeySet();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            final var result = Matrices.zipToDouble(List.of(first, second), (long[] values) -> {
                final Thread owner = owners.putIfAbsent(values, Thread.currentThread());
                assertTrue(owner == null || owner == Thread.currentThread(), "Parallel callback arrays must stay thread-confined");
                return (double) values[0] + values[1];
            }, true);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 6.0d, 8.0d }, { 10.0d, 12.0d } }), result);
            assertTrue(owners.size() >= 1 && owners.size() <= 4);

            final var unshared = Matrices.zipToDouble(List.of(first, second), (long[] values) -> {
                assertTrue(freshArrays.add(values), "Unshared callback must receive a fresh array per cell");
                return (double) values[0] + values[1];
            }, false);
            assertEquals(result, unshared);
            assertEquals(4, freshArrays.size());
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), first);
            assertEquals(LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } }), second);
        }
    }

    @Nested
    class ResolveCommonAssignableTypeTests {

        // The JVM can load both a common supertype and its subclasses before resolving
        // every method's return type. Simulate an absent optional dependency at that point.
        private static URLClassLoader withoutOptionalType() {
            final URL tests = codeSourceLocation(MatricesTest.class);
            return new URLClassLoader(new URL[] { tests }, ClassLoader.getPlatformClassLoader()) {
                @Override
                protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                    if (name.equals(OptionalTypeFixtures.OptionalType.class.getName())) {
                        throw new ClassNotFoundException(name);
                    }

                    return super.loadClass(name, resolve);
                }
            };
        }

        @Test
        public void ranksDistanceBeforeSpecificity() {
            final java.io.Closeable closeable = () -> {
            };
            final java.nio.channels.Channel channel = new java.nio.channels.Channel() {
                @Override
                public boolean isOpen() {
                    return true;
                }

                @Override
                public void close() {
                    // No resources are owned by this inference fixture.
                }
            };
            final Class<?> leftType = closeable.getClass();
            final Class<?> rightType = channel.getClass();
            assertTrue(java.io.Closeable.class.isAssignableFrom(leftType));
            assertTrue(java.io.Closeable.class.isAssignableFrom(rightType));
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(leftType, rightType));
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(rightType, leftType));

            final Matrix<Object> left = Matrix.wrap((Object[][]) Array.newInstance(leftType, 1, 1));
            final Matrix<Object> right = Matrix.wrap((Object[][]) Array.newInstance(rightType, 1, 1));
            left.set(0, 0, closeable);
            right.set(0, 0, channel);

            assertEquals(Object.class, left.stackVertically(right).elementType());
            assertEquals(Object.class, left.stackHorizontally(right).elementType());
            assertEquals(Object.class, Matrices.zip(List.of(left, right), (a, b) -> a).elementType());

            final Matrix<java.io.Closeable> typedLeft = Matrix.copyOf(java.io.Closeable.class, new java.io.Closeable[][] { { closeable } });
            final Matrix<java.io.Closeable> typedRight = Matrix.copyOf(java.io.Closeable.class, new java.io.Closeable[][] { { channel } });
            assertEquals(java.io.Closeable.class, typedLeft.stackVertically(typedRight, java.io.Closeable.class).elementType());
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void subtypeTieIsOrderIndependent() {
            assertEquals(BOther.class, Matrices.resolveCommonAssignableType(TieBreakFirst.class, TieBreakSecond.class));
            assertEquals(BOther.class, Matrices.resolveCommonAssignableType(TieBreakSecond.class, TieBreakFirst.class));

            final Matrix<Object> first = (Matrix) Matrix.wrap(new TieBreakFirst[][] { { new TieBreakFirst() } });
            final Matrix<Object> second = (Matrix) Matrix.wrap(new TieBreakSecond[][] { { new TieBreakSecond() } });

            final Matrix<Object> firstOrder = Matrices.zip(List.of(first, second), (left, right) -> left);
            final Matrix<Object> reverseOrder = Matrices.zip(List.of(second, first), (left, right) -> left);

            assertEquals(BOther.class, firstOrder.elementType());
            assertEquals(BOther.class, reverseOrder.elementType());
        }

        @Test
        public void optionalTypeTokensKeepTheirInferenceSemantics() {
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(null, null));
            assertEquals(String.class, Matrices.resolveCommonAssignableType(String.class, null));
            assertEquals(String.class, Matrices.resolveCommonAssignableType(null, String.class));

            final Matrix<String> matrix = Matrix.newResult(new String[][] { { null } }, null, 1);
            assertEquals(String.class, matrix.elementType);
            assertNull(matrix.get(0, 0));
        }

        @Test
        public void resolvesSuperclassAndArrayComponents() {
            assertEquals(Number.class, Matrices.resolveCommonAssignableType(Integer.class, Number.class));
            assertEquals(Number[].class, Matrices.resolveCommonAssignableType(Integer[].class, Double[].class));
            assertEquals(Number[][].class, Matrices.resolveCommonAssignableType(Integer[][].class, Double[][].class));
            assertEquals(Serializable.class, Matrices.resolveCommonAssignableType(int[].class, String[].class));
            assertEquals(Serializable.class, Matrices.resolveCommonAssignableType(String[].class, int[].class));
            assertEquals(Serializable.class, Matrices.resolveCommonAssignableType(int[].class, long[].class));
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(String[].class, Runnable.class));
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(Runnable.class, AutoCloseable.class));
        }

        @Test
        public void prefersRicherInterfaceAtEqualDistance() {
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonAssignableType(UnaryOperatorFirst.class, BinaryOperatorFirst.class));
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonAssignableType(BinaryOperatorFirst.class, UnaryOperatorFirst.class));
        }

        @Test
        public void interfaceRankingFiltersByMethodCountThenSpecificityInEitherOrder() {
            assertSame(FoldSub.class, Matrices.resolveCommonAssignableType(FoldLeft.class, FoldRight.class));
            assertSame(FoldSub.class, Matrices.resolveCommonAssignableType(FoldRight.class, FoldLeft.class));
        }

        @Test
        @SuppressWarnings({ "deprecation", "rawtypes", "unchecked" })
        public void inferredStacksAndFoldsDoNotRequireUnrelatedSuperclassMethodSignatures() throws Exception {
            try (var loader = withoutOptionalType()) {
                final Class<?> parent = loader.loadClass(OptionalTypeFixtures.Parent.class.getName());
                final Class<?> left = loader.loadClass(OptionalTypeFixtures.Left.class.getName());
                final Class<?> right = loader.loadClass(OptionalTypeFixtures.Right.class.getName());
                final Class<?> third = loader.loadClass(OptionalTypeFixtures.Third.class.getName());
                assertThrows(NoClassDefFoundError.class, parent::getMethods);

                final Matrix<Object> a = (Matrix) Matrix.empty(left);
                final Matrix<Object> b = (Matrix) Matrix.empty(right);
                final Matrix<Object> c = (Matrix) Matrix.empty(third);
                assertSame(parent, a.stackHorizontally(b).elementType());
                assertSame(parent, Matrices.stackVertically(List.of(a, b, c)).elementType());
                assertSame(parent, Matrices.zip(List.of(c, b, a), (x, y) -> x).elementType());
                assertSame(parent.arrayType(), Matrices.resolveCommonAssignableType(left.arrayType(), right.arrayType()));
            }
        }

        @Test
        public void disjointTypesRetainTheirCommonArrayDimensionsInEitherOrder() {
            for (final Class<?>[] types : List.of(new Class<?>[] { OptionalTypeFixtures.First.class, OptionalTypeFixtures.Second.class },
                    new Class<?>[] { OptionalTypeFixtures.Left.class, OptionalTypeFixtures.OptionalType.class })) {
                final Class<?> a = types[0].arrayType().arrayType();
                final Class<?> b = types[1].arrayType().arrayType();
                assertSame(Object[][].class, Matrices.resolveCommonAssignableType(a, b));
                assertSame(Object[][].class, Matrices.resolveCommonAssignableType(b, a));
            }
        }

        @Test
        public void unresolvedInterfaceSignaturesUseAnOrderIndependentTieBreak() throws Exception {
            // With all signatures present, the interface with more methods still wins.
            assertSame(OptionalTypeFixtures.Second.class,
                    Matrices.resolveCommonAssignableType(OptionalTypeFixtures.FirstThenSecond.class, OptionalTypeFixtures.SecondThenFirst.class));

            try (var loader = withoutOptionalType()) {
                final Class<?> first = loader.loadClass(OptionalTypeFixtures.First.class.getName());
                final Class<?> a = loader.loadClass(OptionalTypeFixtures.FirstThenSecond.class.getName());
                final Class<?> b = loader.loadClass(OptionalTypeFixtures.SecondThenFirst.class.getName());
                assertSame(first, Matrices.resolveCommonAssignableType(a, b));
                assertSame(first, Matrices.resolveCommonAssignableType(b, a));
            }
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked", "deprecation" })
        public void aTieBetweenDistinctInterfacesWithTheSameNameCannotDependOnDiscoveryOrder() throws Exception {
            final URL[] tests = { codeSourceLocation(MatricesTest.class) };
            // Two independent libraries each load their own Marker. Both are inherited through
            // different paths, in opposite orders, with equal distances and method counts.
            try (var x = new URLClassLoader(tests, ClassLoader.getPlatformClassLoader());
                 var y = new URLClassLoader(tests, ClassLoader.getPlatformClassLoader());
                 var bridge = new URLClassLoader(tests, ClassLoader.getPlatformClassLoader()) {
                     @Override
                     protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                         if (name.equals(X1.class.getName()) || name.equals(X2.class.getName())) {
                             return x.loadClass(name);
                         }
                         if (name.equals(Y1.class.getName()) || name.equals(Y2.class.getName())) {
                             return y.loadClass(name);
                         }
                         return super.loadClass(name, resolve);
                     }
                 }) {
                assertNotSame(x.loadClass(Marker.class.getName()), y.loadClass(Marker.class.getName()));
                final Class<?> first = bridge.loadClass(First.class.getName());
                final Class<?> second = bridge.loadClass(Second.class.getName());
                assertSame(Object.class, Matrices.resolveCommonAssignableType(first, second));
                assertSame(Object.class, Matrices.resolveCommonAssignableType(second, first));
                assertSame(Object[].class, Matrices.resolveCommonAssignableType(first.arrayType(), second.arrayType()));
                assertSame(Object[].class, Matrices.resolveCommonAssignableType(second.arrayType(), first.arrayType()));

                final Matrix<Object> a = (Matrix) Matrix.empty(first);
                final Matrix<Object> b = (Matrix) Matrix.empty(second);
                assertSame(Object.class, a.stackVertically(b).elementType());
                assertSame(Object.class, b.stackVertically(a).elementType());
                assertSame(Object.class, Matrices.zip(List.of(a, b), (left, right) -> left).elementType());
                assertSame(Object.class, Matrices.zip(List.of(b, a), (left, right) -> left).elementType());
            }
        }
    }

    @Nested
    class ResolveCommonElementTypeTests {

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void resolvesReferenceArrayDimensionsAndPrimitiveArrays() {
            assertEquals(Number[].class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(Integer[].class), Matrix.empty(Double[].class) }));
            assertEquals(Number[][].class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(Integer[][].class), Matrix.empty(Double[][].class) }));
            assertEquals(Serializable.class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(int[].class), Matrix.empty(String[].class) }));
            assertEquals(Serializable.class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(String[].class), Matrix.empty(int[].class) }));
            assertEquals(Object.class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(Runnable.class), Matrix.empty(AutoCloseable.class) }));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void prefersRicherInterfaceAtEqualDistance() {
            final var unaryFirst = Matrix.empty(UnaryOperatorFirst.class);
            final var binaryFirst = Matrix.empty(BinaryOperatorFirst.class);
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonElementType(new Matrix[] { unaryFirst, binaryFirst }));
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonElementType(new Matrix[] { binaryFirst, unaryFirst }));
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        @Test
        public void acceptsMatricesContainingNullValues() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { null } });
            assertEquals(String.class, Matrices.resolveCommonElementType(new Matrix[] { matrix, Matrix.empty(String.class) }));
            assertNull(matrix.get(0, 0));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void directParentWinsOverInterfaceAtEqualDistanceEvenForRepeatedArrayTypes() {
            final Matrix<?> a = Matrix.empty(FoldChildFirst[][].class);
            final Matrix<?> b = Matrix.empty(FoldChildSecond[][].class);
            final Matrix<?> c = Matrix.empty(FoldChildThird[][].class);
            assertSame(FoldParent[][].class, Matrices.resolveCommonElementType(new Matrix[] { a, b, a, b }));
            assertSame(FoldParent[][].class, Matrices.resolveCommonElementType(new Matrix[] { c, a, b, c }));
            assertSame(FoldMarker[][].class, Matrices.resolveCommonElementType(new Matrix[] { a, b, Matrix.empty(FoldMarker[][].class), c }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(new Matrix[] { a, b, a, null }));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void directInterfaceIntersectionIncludesEveryDistinctInputAndFallsBackToInheritedTypes() {
            final Matrix<?> left = Matrix.empty(DirectLeft.class);
            final Matrix<?> middle = Matrix.empty(DirectMiddle.class);
            final Matrix<?> right = Matrix.empty(DirectRight.class);
            final Matrix<?> indirect = Matrix.empty(DirectIndirect.class);
            assertSame(DirectCommon.class, Matrices.resolveCommonElementType(new Matrix[] { left, middle, left, right, middle }));
            assertSame(DirectCommon.class, Matrices.resolveCommonElementType(new Matrix[] { right, middle, left, right, indirect }));
            assertSame(DirectCommon.class, Matrices.resolveCommonAssignableType(DirectLeft.class, DirectIndirect.class));
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        @Test
        public void rejectsNullAndEmptyInputs() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(null));
            final IllegalArgumentException empty = assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(new Matrix[0]));
            assertTrue(empty.getMessage().contains("matrices"), empty.getMessage());

            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { null } });
            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.resolveCommonElementType(new Matrix[] { matrix, null }));
            assertTrue(failure.getMessage().contains("matrices[1]"), failure.getMessage());
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked", "deprecation" })
        public void commonElementTypeIsAnInputTypeThatIsAssignableFromEveryOtherInput() {
            // HierarchyLeaf reaches HierarchyMarker in one step and HierarchyBase in three, so the distance ranking alone prefers
            // HierarchyMarker, an interface wider than both inputs. The two-type resolution returns HierarchyBase, and the n-ary one must agree.
            assertEquals(HierarchyBase.class, Matrices.resolveCommonAssignableType(HierarchyLeaf.class, HierarchyBase.class));
            assertEquals(HierarchyBase.class,
                    Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(HierarchyLeaf.class), Matrix.empty(HierarchyBase.class) }));
            assertEquals(HierarchyBase.class,
                    Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(HierarchyBase.class), Matrix.empty(HierarchyLeaf.class) }));
            assertEquals(HierarchyBase.class, Matrices.resolveCommonElementType(
                    new Matrix[] { Matrix.empty(HierarchyLeaf.class), Matrix.empty(HierarchyBase.class), Matrix.empty(HierarchyMiddle.class) }));
            assertEquals(HierarchyBase[].class,
                    Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(HierarchyLeaf[].class), Matrix.empty(HierarchyBase[].class) }));
            assertEquals(HierarchyLeaf.class,
                    Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(HierarchyLeaf.class), Matrix.empty(HierarchyLeaf.class) }));

            final HierarchyBase[] baseRow = { new HierarchyBase(), new HierarchyLeaf() };
            final Matrix<HierarchyBase> leaves = new Matrix<>(new HierarchyLeaf[][] { { new HierarchyLeaf(), new HierarchyLeaf() } });
            final Matrix<HierarchyBase> bases = new Matrix<>(HierarchyBase.class, new HierarchyBase[][] { baseRow });
            final Matrix<HierarchyBase> zipped = Matrices.zip(List.of(leaves, bases), (x, y) -> y);

            // Before the fix the result rows were HierarchyMarker[], so this assignment threw ClassCastException.
            final HierarchyBase[] row = zipped.rowCopy(0);
            assertArrayEquals(baseRow, row);
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void resolveCommonElementTypeIsInvariantToDuplicateInputTypes() {
            // Summed over DISTINCT types {TypeA, TypeB}: NearForA = 1 + 3 = 4, NearForB = 3 + 2 = 5, so NearForA wins.
            final Matrix a = Matrix.empty(TypeA.class);
            final Matrix b = Matrix.empty(TypeB.class);

            assertEquals(NearForA.class, Matrices.resolveCommonElementType(new Matrix[] { a, b }));
            assertEquals(NearForA.class, Matrices.resolveCommonElementType(new Matrix[] { b, a }));
            assertEquals(NearForA.class, Matrices.resolveCommonElementType(new Matrix[] { a, a, a, b }));
            assertEquals(NearForA.class, Matrices.resolveCommonElementType(new Matrix[] { a, b, b, b }));
            assertEquals(NearForA.class, Matrices.resolveCommonElementType(new Matrix[] { b, b, a, b, b }));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void resolveCommonElementTypeIsLinearOnLargeHomogeneousAndHeterogeneousCollections() {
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
    }

    @Nested
    class ContractsTests {

        @Test
        public void toStringAndDatasetFormattingMatchBoxedMatrix() {
            final ByteMatrix mx = ByteMatrix.range((byte) 0, (byte) 8).reshape(2, 4);

            assertEquals("[[0, 1, 2, 3], [4, 5, 6, 7]]", mx.toString());
            assertEquals(mx.toString(), mx.boxed().toString());
            assertDoesNotThrow(() -> {
                mx.println();
                mx.boxed().println();

                N.println(Strings.repeat('-', 80));

                N.println(mx);
                N.println(mx.boxed());

                mx.boxed().toDataset(N.asList("a", "b", "c", "d")).println();
                mx.boxed().toTransposedDataset(N.asList("a", "b")).println();
            });
        }

        @Test
        public void matrixMultiplySmokeChecksByteAndIntMatrices() {
            {
                final ByteMatrix mxa = ByteMatrix.range((byte) 0, (byte) 8).reshape(2, 4);
                final ByteMatrix mxb = ByteMatrix.range((byte) 0, (byte) 8).reshape(4, 2);
                final ByteMatrix result = mxa.matrixMultiply(mxb);

                assertEquals((byte) 28, result.get(0, 0));
                assertEquals((byte) 34, result.get(0, 1));
                assertEquals((byte) 76, result.get(1, 0));
                assertEquals((byte) 98, result.get(1, 1));
                assertDoesNotThrow(() -> {
                    mxa.println();
                    mxb.println();
                    result.println();
                });
            }

            N.println(Strings.repeat('=', 80));
            N.println(Strings.repeat('=', 80));

            {
                final IntMatrix mxa = IntMatrix.range(0, 8).reshape(2, 4);
                final IntMatrix mxb = IntMatrix.range(0, 8).reshape(4, 2);
                final IntMatrix result = mxa.matrixMultiply(mxb);

                assertEquals(28, result.get(0, 0));
                assertEquals(34, result.get(0, 1));
                assertEquals(76, result.get(1, 0));
                assertEquals(98, result.get(1, 1));
                assertDoesNotThrow(() -> {
                    mxa.println();
                    mxb.println();
                    result.println();
                });
            }
        }

        @Test
        public void matrixMultiplyRunsInSequentialAndParallelProfilerModes() {
            final int rows = 200;
            final int columnCount = 300;
            final int[][] a = new int[rows][columnCount];
            final int[][] b = new int[columnCount][rows];

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < columnCount; j++) {
                    a[i][j] = 1;
                    b[j][i] = 2;
                }
            }

            final IntMatrix mxa = IntMatrix.wrap(a);
            final IntMatrix mxb = IntMatrix.wrap(b);
            final IntMatrix mxc = mxa.matrixMultiply(mxb);

            assertEquals(rows, mxc.rowCount());
            assertEquals(rows, mxc.columnCount());
            assertEquals(columnCount * 2, mxc.get(0, 0));
            assertEquals(columnCount * 2, mxc.get(rows - 1, rows - 1));

            assertDoesNotThrow(() -> Profiler.run(1, 1, 1, "seq-multiply(" + rows + ", " + columnCount + ")", () -> {
                Matrices.setParallelMode(ParallelMode.FORCE_OFF);
                mxa.matrixMultiply(mxb);
            }).printResult());

            assertDoesNotThrow(() -> Profiler.run(1, 1, 1, "parallel-multiply(" + rows + ", " + columnCount + ")", () -> {
                Matrices.setParallelMode(ParallelMode.FORCE_ON);
                mxa.matrixMultiply(mxb);
            }).printResult());
        }
    }
}
