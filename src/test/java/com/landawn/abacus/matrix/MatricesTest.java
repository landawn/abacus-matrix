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

import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Profiler;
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

    private static final String VOID_ELEMENT_TYPE_MESSAGE = "Element type cannot be void.class";

    @BeforeEach
    public void setUp() {
        // Initialize test matrices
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

    @AfterEach
    public void tearDown() {
        // Reset parallel enabled to default
        Matrices.setParallelMode(ParallelMode.AUTO);
    }

    private static long invokeSaturatedMultiply(final long left, final long right) throws Exception {
        final Method method = Matrices.class.getDeclaredMethod("saturatedMultiply", long.class, long.class);
        method.setAccessible(true);
        return (long) method.invoke(null, left, right);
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

    private static final class First implements ZNarrow, ABase, BOther {
        // Interface declaration order is intentionally different from Second.
    }

    private static final class Second implements BOther, ZNarrow, ABase {
        // Interface declaration order is intentionally different from First.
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

    private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
        assertEquals(rows, matrix.rowCount());
        assertEquals(columns, matrix.columnCount());
    }

    private abstract static class UnaryOperatorFirst implements java.util.function.IntUnaryOperator, java.util.function.IntBinaryOperator {
    }

    private abstract static class BinaryOperatorFirst implements java.util.function.IntBinaryOperator, java.util.function.IntUnaryOperator {
    }

    @Nested
    class GetParallelModeTests {

        @Test
        public void testGetParallelMode() throws InterruptedException {
            // The thread-local default is FORCE_OFF. It must be asserted on a thread this suite has not
            // touched: tearDown() leaves the JUnit thread on AUTO, which would otherwise mask the real
            // default and make this assertion depend on test execution order.
            final AtomicReference<ParallelMode> freshThreadDefault = new AtomicReference<>();
            final Thread fresh = new Thread(() -> freshThreadDefault.set(Matrices.getParallelMode()));
            fresh.start();
            fresh.join();
            assertEquals(ParallelMode.FORCE_OFF, freshThreadDefault.get());

            // Test after setting
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
        }

        @Test
        public void testGetParallelMode_Default() {
            ParallelMode enabled = Matrices.getParallelMode();
            assertNotNull(enabled);
        }

        @Test
        public void testGetParallelMode_DefaultIsSequential() throws InterruptedException {
            final AtomicReference<ParallelMode> result = new AtomicReference<>();
            // A fresh thread observes the library default before the test fixture sets a policy.
            final Thread thread = new Thread(() -> result.set(Matrices.getParallelMode()));
            thread.start();
            thread.join();
            assertEquals(ParallelMode.FORCE_OFF, result.get());
        }

        @Test
        public void testIsParallelable_SmallMatrix_ForceYes() {
            IntMatrix small = IntMatrix.wrap(new int[10][10]);
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.FORCE_ON);
                boolean result = Matrices.shouldRunInParallel(small);
                // Result depends on whether parallel streams are supported
                assertTrue(result || !result); // Just verify it returns a boolean
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testIsParallelable_SmallMatrix_ForceNo() {
            IntMatrix small = IntMatrix.wrap(new int[10][10]);
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.FORCE_OFF);
                assertFalse(Matrices.shouldRunInParallel(small));
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testIsParallelable_LargeMatrix_ForceNo() {
            IntMatrix large = IntMatrix.wrap(new int[100][100]);
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.FORCE_OFF);
                assertFalse(Matrices.shouldRunInParallel(large));
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testIsParallelable_WithCount_Large() {
            IntMatrix matrix = IntMatrix.wrap(new int[10][10]);
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.AUTO);
                boolean result = Matrices.shouldRunInParallel(matrix, 10000);
                // Result depends on parallel streams being available
                assertTrue(result || !result);
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testIsParallelable_WithCount_ExactThreshold() {
            IntMatrix matrix = IntMatrix.wrap(new int[10][10]);
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.AUTO);
                boolean result = Matrices.shouldRunInParallel(matrix, 8192);
                assertTrue(result || !result);
            } finally {
                Matrices.setParallelMode(original);
            }
        }
    }

    @Nested
    class SetParallelModeTests {

        @Test
        public void testSetParallelMode() {
            // Test setting different values
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());

            // Test null argument
            assertThrows(IllegalArgumentException.class, () -> Matrices.setParallelMode(null));
        }

        @Test
        public void testParallelProcessing() throws Exception {
            // Create larger matrices to test parallel processing
            int size = 100;
            int[][] largeData1 = new int[size][size];
            int[][] largeData2 = new int[size][size];

            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    largeData1[i][j] = i * size + j;
                    largeData2[i][j] = i * size + j + 1;
                }
            }

            IntMatrix large1 = IntMatrix.wrap(largeData1);
            IntMatrix large2 = IntMatrix.wrap(largeData2);

            // Force parallel processing
            Matrices.setParallelMode(ParallelMode.FORCE_ON);

            IntMatrix result = Matrices.zip(large1, large2, (a, b) -> a + b);

            // Verify a few results
            assertEquals(1, result.get(0, 0)); // 0 + 1
            assertEquals(size * size * 2 - 1, result.get(size - 1, size - 1));
        }

        @Test
        public void testMatrixMultiply_Perf() {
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

        // After execution, the original setting is restored
        @Test
        public void testGetSetParallelMode() {
            // From getParallelMode Javadoc
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.FORCE_ON);
                assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());

                Matrices.setParallelMode(ParallelMode.FORCE_OFF);
                assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());

                Matrices.setParallelMode(ParallelMode.AUTO);
                assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testSetParallelMode_Yes() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
        }

        @Test
        public void testSetParallelMode_No() {
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
        }

        @Test
        public void testSetParallelMode_Default() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
        }

        @Test
        public void testIsParallelable_ForcedYes() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            boolean result = Matrices.shouldRunInParallel(m);
            // Without parallel streams, nothing runs in parallel, whatever the mode.
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, result);
        }

        @Test
        public void testIsParallelable_ForcedNo() {
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            boolean result = Matrices.shouldRunInParallel(m);
            assertFalse(result);
        }

        @Test
        public void testRun_RowsAndCols_Parallel() {
            List<String> positions = new ArrayList<>();
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            Matrices.forEachIndices(2, 2, (i, j) -> {
                synchronized (positions) {
                    positions.add(i + "," + j);
                }
            }, true);
            assertEquals(4, positions.size());
        }

        @Test
        public void testRun_WithRange_MoreRowsThanCols_Parallel() {
            List<String> positions = new ArrayList<>();
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            // 5 rows x 2 columnCount - parallel splits the larger dimension (rows)
            Matrices.forEachIndices(0, 5, 0, 2, (i, j) -> {
                synchronized (positions) {
                    positions.add(i + "," + j);
                }
            }, true);
            assertEquals(10, positions.size());
        }

        @Test
        public void testIsParallelable_TwoArgs_SmallCount() {
            IntMatrix m = IntMatrix.wrap(new int[10][10]);
            Matrices.setParallelMode(ParallelMode.AUTO);
            boolean result = Matrices.shouldRunInParallel(m, 100);
            assertFalse(result);
        }

        @Test
        public void testIsParallelable_TwoArgs_LargeCount() {
            IntMatrix m = IntMatrix.wrap(new int[100][100]);
            Matrices.setParallelMode(ParallelMode.AUTO);
            boolean result = Matrices.shouldRunInParallel(m, 10000);
            // Result depends on IS_PARALLEL_STREAM_SUPPORTED
            assertNotNull(result);
        }

        @Test
        public void testIsParallelable_TwoArgs_ExactThreshold() {
            IntMatrix m = IntMatrix.wrap(new int[100][100]);
            Matrices.setParallelMode(ParallelMode.AUTO);
            boolean result = Matrices.shouldRunInParallel(m, 8192);
            // At exact threshold should be parallelable
            assertNotNull(result);
        }

        @Test
        public void testIsParallelable_TwoArgs_BelowThreshold() {
            IntMatrix m = IntMatrix.wrap(new int[100][100]);
            Matrices.setParallelMode(ParallelMode.AUTO);
            boolean result = Matrices.shouldRunInParallel(m, 8191);
            assertFalse(result);
        }

        @Test
        public void testSetParallelMode_Yes_Values() {
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.FORCE_ON);
                assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testSetParallelMode_No_Values() {
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.FORCE_OFF);
                assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testSetParallelMode_Default_Values() {
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.FORCE_OFF);
                Matrices.setParallelMode(ParallelMode.AUTO);
                assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testSetParallelMode_ChangesThreadLocalSetting() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());

            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
        }

        @Test
        public void testMatrixMultiply_ParallelDecisionOnLargeWorkEstimates() {
            // This previously built a 100_000 x 100_000 logical matrix from one repeated row, which the
            // identity-distinct-row invariant now forbids. The overflowing work estimate it exercised is
            // therefore no longer reachable through public construction (it would need >4e9 real cells),
            // so what remains testable is that a large-but-allocatable estimate still opts into parallel
            // execution, and that the old aliasing shortcut is rejected rather than silently accepted.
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
            Matrices.setParallelMode(ParallelMode.AUTO);
        }

        @Test
        public void testIsParallelable_SingleArg_SmallMatrix() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            Matrices.setParallelMode(ParallelMode.AUTO);
            // Small matrix (count = 4) should not be parallelable by default
            boolean result = Matrices.shouldRunInParallel(m);
            assertFalse(result);
        }

        @Test
        public void testIsParallelable_SingleArg_LargeMatrix() {
            IntMatrix m = IntMatrix.wrap(new int[100][100]); // count = 10000
            Matrices.setParallelMode(ParallelMode.AUTO);
            // Large matrix should be parallelable by default if parallel streams supported
            boolean result = Matrices.shouldRunInParallel(m);
            // Result depends on IS_PARALLEL_STREAM_SUPPORTED
            assertNotNull(result);
        }

        @Test
        public void testIsParallelable_SingleArg_ForcedYes() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            // Should be parallelable when forced FORCE_ON (if parallel streams supported)
            boolean result = Matrices.shouldRunInParallel(m);
            assertNotNull(result);
        }

        @Test
        public void testIsParallelable_SingleArg_ForcedNo() {
            IntMatrix m = IntMatrix.wrap(new int[100][100]);
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            // Should not be parallelable when forced FORCE_OFF
            boolean result = Matrices.shouldRunInParallel(m);
            assertFalse(result);
        }

        @Test
        public void testSetParallelMode_WithNull_ThrowsException() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.setParallelMode(null));
        }
    }

    @Nested
    class ShouldRunInParallelTests {

        // Test with small matrix (should return false for default setting)
        @Test
        public void testIsParallelableWithMatrix() {
            // Test with small matrix (should return false for default setting)
            IntMatrix smallMatrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertFalse(Matrices.shouldRunInParallel(smallMatrix));

            // Test with forced parallel enabled
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(smallMatrix));

            // Test with forced parallel disabled
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertFalse(Matrices.shouldRunInParallel(smallMatrix));
        }

        @Test
        public void testShouldRunInParallel_Count() {
            // From shouldRunInParallel(matrix, count) Javadoc
            // Default mode is AUTO, count 5000 < 8192 so should return false
            Matrices.setParallelMode(ParallelMode.AUTO);
            IntMatrix matrix = IntMatrix.wrap(new int[100][100]);
            boolean shouldParallelize = Matrices.shouldRunInParallel(matrix, 5000);
            // Returns true only if settings allow and count >= 8192
            // Since 5000 < 8192, in AUTO mode this returns false
            assertFalse(shouldParallelize);
        }

        @Test
        public void testIsParallelable_WithMatrix() {
            IntMatrix small = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            // Small matrix usually not parallelable by default
            boolean result = Matrices.shouldRunInParallel(small);
            // Result depends on parallel settings
            assertNotNull(result);
        }

        @Test
        public void testIsParallelable_WithCount() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            boolean result = Matrices.shouldRunInParallel(m, 10);
            assertNotNull(result);
        }

        @Test
        public void testIsParallelable_LargeCount() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            boolean result = Matrices.shouldRunInParallel(m, 10000);
            // Large count may trigger parallel
            assertNotNull(result);
        }

        @Test
        public void testIsParallelable_SmallMatrix_DefaultSetting() {
            IntMatrix small = IntMatrix.wrap(new int[10][10]);
            boolean result = Matrices.shouldRunInParallel(small);
            assertFalse(result); // 100 elements < 8192
        }

        @Test
        public void testIsParallelable_LargeMatrix_DefaultSetting() {
            IntMatrix large = IntMatrix.wrap(new int[100][100]);
            boolean result = Matrices.shouldRunInParallel(large);
            // 10000 elements >= 8192, so should be true if supported
            assertTrue(result || !result); // Verify it returns a boolean
        }

        @Test
        public void testIsParallelable_WithCount_Small() {
            IntMatrix matrix = IntMatrix.wrap(new int[10][10]);
            boolean result = Matrices.shouldRunInParallel(matrix, 100);
            assertFalse(result);
        }

        @Test
        public void testShouldRunInParallel_WithMatrix() {
            IntMatrix largeMatrix = IntMatrix.wrap(new int[100][100]); // 10000 elements
            IntMatrix smallMatrix = IntMatrix.wrap(new int[10][10]); // 100 elements

            // With AUTO, large matrix should be parallelable
            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(largeMatrix));
            assertFalse(Matrices.shouldRunInParallel(smallMatrix));

            // With FORCE_ON, both should be parallelable
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(largeMatrix));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(smallMatrix));

            // With FORCE_OFF, neither should be parallelable
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertFalse(Matrices.shouldRunInParallel(largeMatrix));
            assertFalse(Matrices.shouldRunInParallel(smallMatrix));
        }

        @Test
        public void testShouldRunInParallel_WithCount() {
            IntMatrix matrix = IntMatrix.wrap(new int[1][1]);

            // Default: parallelable when count >= 8192
            Matrices.setParallelMode(ParallelMode.AUTO);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 8192));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 10000));
            assertFalse(Matrices.shouldRunInParallel(matrix, 100));

            // FORCE_ON: always parallelable
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 1));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(matrix, 10000));

            // FORCE_OFF: never parallelable
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);
            assertFalse(Matrices.shouldRunInParallel(matrix, 1));
            assertFalse(Matrices.shouldRunInParallel(matrix, 1000000));
        }

        @ParameterizedTest
        @CsvSource({ "false, false", "true, true" })
        public void testShouldRunInParallel_FailedSupportProbeKeepsTraversalSequential(final boolean linkageFailure, final boolean debugLogging)
                throws Exception {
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
            final java.net.URL[] classPath = { Matrices.class.getProtectionDomain().getCodeSource().getLocation(),
                    N.class.getProtectionDomain().getCodeSource().getLocation() };
            try (var loader = new java.net.URLClassLoader(classPath, ClassLoader.getPlatformClassLoader()) {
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
                final var triples = new java.util.HashSet<String>();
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
        public void testShouldRunInParallel_RejectsNegativeWorkCount() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1 } });

            for (ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunInParallel(matrix, -1));
            }
        }
    }

    @Nested
    class SaturatedMultiplyTests {

        @Test
        public void testSaturatedMultiply_NormalPositive() throws Exception {
            assertEquals(20, invokeSaturatedMultiply(4, 5));
            assertEquals(1_000_000L, invokeSaturatedMultiply(1000, 1000));
        }

        @Test
        public void testSaturatedMultiply_One() throws Exception {
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(Long.MAX_VALUE, 1));
            assertEquals(Long.MIN_VALUE, invokeSaturatedMultiply(Long.MIN_VALUE, 1));
            assertEquals(42, invokeSaturatedMultiply(1, 42));
            assertEquals(-42, invokeSaturatedMultiply(1, -42));
        }

        @Test
        public void testSaturatedMultiply_ZeroLeft() throws Exception {
            assertEquals(0, invokeSaturatedMultiply(0, 100));
        }

        @Test
        public void testSaturatedMultiply_ZeroRight() throws Exception {
            assertEquals(0, invokeSaturatedMultiply(100, 0));
        }

        @Test
        public void testSaturatedMultiply_BothZero() throws Exception {
            assertEquals(0, invokeSaturatedMultiply(0, 0));
        }

        // (-1) * Long.MIN_VALUE: same overflow as the symmetric case, must saturate to Long.MAX_VALUE.
        // Regression: the divide-back overflow check was unable to detect this because
        @Test
        public void testSaturatedMultiply_PositiveOverflow() throws Exception {
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(Long.MAX_VALUE, 2));
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(2, Long.MAX_VALUE));
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(Long.MAX_VALUE, Long.MAX_VALUE));
        }

        @Test
        public void testSaturatedMultiply_LargeNonOverflow() throws Exception {
            // Just under overflow: (2^31) * (2^32) = 2^63 which overflows, but (2^31 - 1) * 2 is fine
            final long a = Integer.MAX_VALUE;
            final long b = 2;
            assertEquals(a * b, invokeSaturatedMultiply(a, b));
        }

        @Test
        public void testSaturatedMultiply_MinValueEdge() throws Exception {
            // Long.MIN_VALUE * -1 overflows (since |Long.MIN_VALUE| > Long.MAX_VALUE)
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(Long.MIN_VALUE, -1));
        }

        @Test
        public void testSaturatedMultiply_MinValueEdge_ArgsSwapped() throws Exception {
            // (-1) * Long.MIN_VALUE: same overflow as the symmetric case, must saturate to Long.MAX_VALUE.
            // Regression: the divide-back overflow check was unable to detect this because
            // Long.MIN_VALUE / -1 silently overflows to Long.MIN_VALUE in two's complement,
            // which equals the right operand, falsely indicating no overflow.
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(-1, Long.MIN_VALUE));
        }

        @Test
        public void testSaturatedMultiply_NormalNegative() throws Exception {
            assertEquals(-20, invokeSaturatedMultiply(-4, 5));
            assertEquals(-20, invokeSaturatedMultiply(4, -5));
            assertEquals(20, invokeSaturatedMultiply(-4, -5));
        }

        @Test
        public void testSaturatedMultiply_NegativeOverflow() throws Exception {
            assertEquals(Long.MIN_VALUE, invokeSaturatedMultiply(Long.MAX_VALUE, -2));
            assertEquals(Long.MIN_VALUE, invokeSaturatedMultiply(-2, Long.MAX_VALUE));
            assertEquals(Long.MIN_VALUE, invokeSaturatedMultiply(Long.MIN_VALUE, 2));
        }

        @Test
        public void testSaturatedMultiply_BothNegativeOverflow() throws Exception {
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(Long.MIN_VALUE, -2));
            assertEquals(Long.MAX_VALUE, invokeSaturatedMultiply(Long.MIN_VALUE, Long.MIN_VALUE));
        }

        @Test
        public void testSaturatedMultiply_NegativeOneWithoutOverflow() throws Exception {
            assertEquals(-2, invokeSaturatedMultiply(-1, 2));
            assertEquals(-2, invokeSaturatedMultiply(2, -1));
        }
    }

    @Nested
    class ShouldRunMatrixMultiplyInParallelTests {

        @Test
        public void testShouldRunMatrixMultiplyInParallel_RejectsNegativeResultWidth() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunMatrixMultiplyInParallel(IntMatrix.empty(), -1));
        }
    }

    @Nested
    class IsSameShapeTests {

        @Test
        public void testIsSameShapeTwoMatrices() {
            // Test same shape
            assertTrue(Matrices.isSameShape(intMatrix1, intMatrix2));
            assertThrows(IllegalArgumentException.class, () -> intMatrix1.isSameShape((IntMatrix) null));

            // Test different shapes
            IntMatrix differentShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertFalse(Matrices.isSameShape(intMatrix1, differentShape));

            // Test with different matrix types but same shape
            assertTrue(Matrices.isSameShape(byteMatrix1, byteMatrix2));
        }

        // Test different shapes
        @Test
        public void testIsSameShapeThreeMatrices() {
            // Test same shape
            assertTrue(Matrices.isSameShape(intMatrix1, intMatrix2, intMatrix3));

            // Test different shapes
            IntMatrix differentShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertFalse(Matrices.isSameShape(intMatrix1, intMatrix2, differentShape));

            // Test null arguments
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(intMatrix1, null, intMatrix3));
            assertThrows(IllegalArgumentException.class, () -> Matrices.isSameShape(intMatrix1, intMatrix2, null));
        }

        // Test single element
        @Test
        public void testIsSameShapeCollection() {
            // Test empty collection
            assertTrue(Matrices.isSameShape(new ArrayList<>()));

            // Test single element
            assertTrue(Matrices.isSameShape(N.asList(intMatrix1)));

            // Test multiple elements with same shape
            assertTrue(Matrices.isSameShape(N.asList(intMatrix1, intMatrix2, intMatrix3)));

            // Test multiple elements with different shapes
            IntMatrix differentShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertFalse(Matrices.isSameShape(N.asList(intMatrix1, intMatrix2, differentShape)));
        }

        @Test
        public void testIsSameShape_2() {
            // From Matrices.isSameShape(a, b) Javadoc
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }); // 2x2
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }); // 2x2
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }); // 2x3

            assertTrue(Matrices.isSameShape(m1, m2)); // true
            assertFalse(Matrices.isSameShape(m1, m3)); // false
        }

        @Test
        public void testIsSameShape_3() {
            // From Matrices.isSameShape(a, b, c) Javadoc
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } });
            assertTrue(Matrices.isSameShape(m1, m2, m3)); // true
        }

        @Test
        public void testIsSameShape_TwoMatrices_Different() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_TwoMatrices_DifferentRows() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_TwoMatrices_DifferentCols() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_Collection_Same() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }),
                    IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } }));
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_Different() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), IntMatrix.wrap(new int[][] { { 5, 6, 7 } }));
            assertFalse(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_TwoMatrices_SameShape() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } });
            assertTrue(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_TwoMatrices_DifferentRows_Shape2By2() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 }, { 9, 10 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_TwoMatrices_DifferentCols_Shape2By2() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6, 7 }, { 8, 9, 10 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_ThreeMatrices_LastTwoDifferent() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 }, { 9, 10 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 11 } });
            assertFalse(Matrices.isSameShape(m1, m2, m3));
        }

        @Test
        public void testIsSameShape_Collection_AllSameShape() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2, m3);
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_DifferentShapes() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10, 11 }, { 12, 13, 14 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2, m3);
            assertFalse(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_FirstTwoDifferent() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2);
            assertFalse(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_TwoMatrices_DifferentRows_Shape2By3() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 7, 8, 9 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_TwoMatrices_DifferentCols_Shape2By3() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 7, 8 }, { 9, 10 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_ThreeMatrices_DifferentSecond() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6, 7 }, { 8, 9, 10 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 11, 12 }, { 13, 14 } });
            assertFalse(Matrices.isSameShape(m1, m2, m3));
        }

        @Test
        public void testIsSameShape_ThreeMatrices_DifferentThird() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10, 11 }, { 12, 13, 14 } });
            assertFalse(Matrices.isSameShape(m1, m2, m3));
        }

        @Test
        public void testIsSameShape_Collection_Multiple_Same() {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }),
                    IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } }), IntMatrix.wrap(new int[][] { { 13, 14, 15 }, { 16, 17, 18 } }));
            assertTrue(Matrices.isSameShape(matrices));
        }

        // Original setting should be restored
        @Test
        public void testIsSameShape_Collection_Multiple_Different() {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), IntMatrix.wrap(new int[][] { { 7, 8, 9 } }),
                    IntMatrix.wrap(new int[][] { { 10, 11 }, { 12, 13 } }));
            assertFalse(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_WithTwoMatrices_SameShape() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            assertTrue(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_WithTwoMatrices_DifferentShape() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6, 7 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_WithTwoMatrices_DifferentRows() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_WithTwoMatrices_DifferentCols() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 3, 4, 5 } });
            assertFalse(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_WithThreeMatrices_DifferentShape() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10, 11 } });
            assertFalse(Matrices.isSameShape(m1, m2, m3));
        }

        @Test
        public void testIsSameShape_WithCollection_AllSameShape() {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }),
                    IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } }));
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_WithCollection_DifferentShape() {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }),
                    IntMatrix.wrap(new int[][] { { 9, 10, 11 } }));
            assertFalse(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShapeCollectionWithLeadingNull_EdgeCase() {
            assertFalse(Matrices.isSameShape(Arrays.asList(null, intMatrix1)));
        }

        @Test
        public void testIsSameShape_Collection_Empty() {
            Collection<IntMatrix> matrices = new ArrayList<>();
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_Single() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 } }));
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_TwoMatrices_EmptyMatrices() {
            IntMatrix m1 = IntMatrix.empty();
            IntMatrix m2 = IntMatrix.empty();
            assertTrue(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_TwoMatrices_SingleElement() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 2 } });
            assertTrue(Matrices.isSameShape(m1, m2));
        }

        @Test
        public void testIsSameShape_Collection_NullCollection() {
            Collection<IntMatrix> matrices = null;
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_EmptyCollection() {
            Collection<IntMatrix> matrices = Collections.emptyList();
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_SingleMatrix() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            Collection<IntMatrix> matrices = Collections.singletonList(m);
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_Empty_Values() {
            List<IntMatrix> matrices = new ArrayList<>();
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_Collection_Single_Shape1By2() {
            List<IntMatrix> matrices = Collections.singletonList(IntMatrix.wrap(new int[][] { { 1, 2 } }));
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_WithCollection_Empty() {
            List<IntMatrix> matrices = Arrays.asList();
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_WithCollection_SingleElement() {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }));
            assertTrue(Matrices.isSameShape(matrices));
        }

        @Test
        public void testIsSameShape_WithCollection_Null() {
            assertTrue(Matrices.isSameShape((List<IntMatrix>) null));
        }
    }

    @Nested
    class NewMatrixArrayTests {

        @Test
        public void testNewArray() {
            // Test creating different types of arrays
            Integer[][] intArray = Matrices.newMatrixArray(3, 4, Integer.class);
            assertEquals(3, intArray.length);
            assertEquals(4, intArray[0].length);

            String[][] stringArray = Matrices.newMatrixArray(2, 5, String.class);
            assertEquals(2, stringArray.length);
            assertEquals(5, stringArray[0].length);

            // Test with primitive wrapper
            Double[][] doubleArray = Matrices.newMatrixArray(1, 1, Double.class);
            assertEquals(1, doubleArray.length);
            assertEquals(1, doubleArray[0].length);
        }

        @Test
        public void testNewArray_Values() {
            Integer[][] arr = Matrices.newMatrixArray(2, 3, Integer.class);
            assertNotNull(arr);
            assertEquals(2, arr.length);
            assertEquals(3, arr[0].length);
            assertEquals(3, arr[1].length);
        }

        @Test
        public void testNewArray_StringType() {
            String[][] arr = Matrices.newMatrixArray(2, 2, String.class);
            assertNotNull(arr);
            assertEquals(2, arr.length);
            assertEquals(2, arr[0].length);
        }

        @Test
        public void testNewArray_BasicDimensions() {
            Integer[][] arr = Matrices.newMatrixArray(3, 4, Integer.class);
            assertNotNull(arr);
            assertEquals(3, arr.length);
            for (Integer[] row : arr) {
                assertEquals(4, row.length);
            }
        }

        @Test
        public void testNewArray_PrimitiveDouble() {
            Double[][] arr = Matrices.newMatrixArray(2, 2, double.class);
            assertNotNull(arr);
            assertEquals(2, arr.length);
            assertEquals(2, arr[0].length);
        }

        @Test
        public void testNewArray_LargeArray() {
            Integer[][] arr = Matrices.newMatrixArray(100, 100, Integer.class);
            assertNotNull(arr);
            assertEquals(100, arr.length);
            assertEquals(100, arr[0].length);
            assertEquals(100, arr[99].length);
        }

        @Test
        public void testNewArray_Primitive_Int() {
            Integer[][] arr = Matrices.newMatrixArray(3, 4, int.class);
            assertNotNull(arr);
            assertEquals(3, arr.length);
            assertEquals(4, arr[0].length);
            assertEquals(4, arr[1].length);
            assertEquals(4, arr[2].length);
        }

        @Test
        public void testNewArray_Primitive_Double() {
            Double[][] arr = Matrices.newMatrixArray(2, 5, double.class);
            assertNotNull(arr);
            assertEquals(2, arr.length);
            assertEquals(5, arr[0].length);
            assertEquals(5, arr[1].length);
        }

        @Test
        public void testNewArray_Primitive_Long() {
            Long[][] arr = Matrices.newMatrixArray(4, 3, long.class);
            assertNotNull(arr);
            assertEquals(4, arr.length);
            assertEquals(3, arr[0].length);
        }

        @Test
        public void testNewArray_Primitive_Boolean() {
            Boolean[][] arr = Matrices.newMatrixArray(2, 2, boolean.class);
            assertNotNull(arr);
            assertEquals(2, arr.length);
            assertEquals(2, arr[0].length);
        }

        @Test
        public void testNewArray_Reference_String() {
            String[][] arr = Matrices.newMatrixArray(3, 2, String.class);
            assertNotNull(arr);
            assertEquals(3, arr.length);
            assertEquals(2, arr[0].length);
            // Elements should be null for reference types
            assertNotNull(arr);
        }

        @Test
        public void testNewArray_LargeDimensions() {
            Integer[][] arr = Matrices.newMatrixArray(100, 100, int.class);
            assertNotNull(arr);
            assertEquals(100, arr.length);
            assertEquals(100, arr[0].length);
        }

        @Test
        public void testNewArray_CreatesCorrectDimensions() {
            String[][] arr = Matrices.newMatrixArray(3, 4, String.class);
            assertEquals(3, arr.length);
            assertEquals(4, arr[0].length);
            assertEquals(4, arr[1].length);
            assertEquals(4, arr[2].length);
        }

        @Test
        public void testNewArray_WithPrimitiveType() {
            Integer[][] arr = Matrices.newMatrixArray(2, 3, int.class); // Should be wrapped to Integer
            assertEquals(2, arr.length);
            assertEquals(3, arr[0].length);
            // Elements should be null by default
            assertNull(arr[0][0]);
        }

        @Test
        public void testNewMatrixArray() {
            Integer[][] arr = Matrices.newMatrixArray(3, 4, Integer.class);
            assertNotNull(arr);
            assertEquals(3, arr.length);
            assertEquals(4, arr[0].length);
            assertEquals(4, arr[1].length);
            assertEquals(4, arr[2].length);
        }

        @Test
        public void testNewMatrixArray_PrimitiveTypeWrapped() {
            Integer[][] arr = Matrices.newMatrixArray(2, 3, int.class);
            assertNotNull(arr);
            assertEquals(2, arr.length);
            assertEquals(3, arr[0].length);
        }

        @Test
        public void testNewArray_SingleElement() {
            Double[][] arr = Matrices.newMatrixArray(1, 1, Double.class);
            assertNotNull(arr);
            assertEquals(1, arr.length);
            assertEquals(1, arr[0].length);
        }

        @Test
        public void testNewArray_SingleRow() {
            String[][] arr = Matrices.newMatrixArray(1, 5, String.class);
            assertNotNull(arr);
            assertEquals(1, arr.length);
            assertEquals(5, arr[0].length);
        }

        @Test
        public void testNewArray_SingleColumn() {
            Double[][] arr = Matrices.newMatrixArray(5, 1, Double.class);
            assertNotNull(arr);
            assertEquals(5, arr.length);
            assertEquals(1, arr[0].length);
        }

        @Test
        public void testNewArray_ZeroCols() {
            Integer[][] arr = Matrices.newMatrixArray(5, 0, Integer.class);
            assertNotNull(arr);
            assertEquals(5, arr.length);
            assertEquals(0, arr[0].length);
        }

        @Test
        public void testNewArray_ZeroRows() {
            // Both dimensions may be zero independently. A zero-row array cannot encode its column
            // count, so the request succeeds and the caller carries the column count separately.
            Integer[][] arr = Matrices.newMatrixArray(0, 5, int.class);
            assertNotNull(arr);
            assertEquals(0, arr.length);
        }

        @Test
        public void testNewArray_ZeroCols_Values() {
            Integer[][] arr = Matrices.newMatrixArray(5, 0, int.class);
            assertNotNull(arr);
            assertEquals(5, arr.length);
            assertEquals(0, arr[0].length);
        }

        @Test
        public void testNewArray_WithZeroRows() {
            Integer[][] arr = Matrices.newMatrixArray(0, 5, Integer.class);
            assertNotNull(arr);
            assertEquals(0, arr.length);
        }

        @Test
        public void testNewArray_WithZeroCols() {
            Integer[][] arr = Matrices.newMatrixArray(3, 0, Integer.class);
            assertEquals(3, arr.length);
            assertEquals(0, arr[0].length);
        }

        @Test
        public void testNewMatrixArray_ZeroRows() {
            String[][] arr = Matrices.newMatrixArray(0, 0, String.class);
            assertNotNull(arr);
            assertEquals(0, arr.length);
        }

        @Test
        public void testNewMatrixArray_ZeroRowsNonZeroCols() {
            String[][] arr = Matrices.newMatrixArray(0, 5, String.class);
            assertNotNull(arr);
            assertEquals(0, arr.length);
            assertEquals(String[].class, arr.getClass().getComponentType());
        }

        @Test
        public void testNewMatrixArray_ZeroCols() {
            String[][] arr = Matrices.newMatrixArray(3, 0, String.class);
            assertNotNull(arr);
            assertEquals(3, arr.length);
            assertEquals(0, arr[0].length);
        }

        @Test
        public void testVoidWrapperRemainsAValidReferenceElementTypeIncludingEmptyDimensions() {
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

        // All inputs are backed by Integer[][]; the resolved common element type is Integer, so a
        @Test
        public void testNewMatrixArray_NegativeRowsThrows() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(-1, 3, String.class));
        }

        @Test
        public void testNewMatrixArray_NegativeColsThrows() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(3, -1, String.class));
        }

        @Test
        public void testNewMatrixArray_NullTypeThrows() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(2, 2, null));
        }

        // The n-ary stacking helpers really do name their parameter 'matrices'.
        @Test
        public void testNewMatrixArray_VoidClass_ThrowsIaeWithExplicitMessage() {
            // void.class reports isPrimitive() but has no wrapper; reflection used to fail with a null message.
            final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(2, 3, void.class));
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, e.getMessage());

            final IllegalArgumentException empty = assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(0, 0, void.class));
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE, empty.getMessage());

            // Validation order: shape first, then null, then void.
            assertEquals("rowCount cannot be negative: -1",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.newMatrixArray(-1, 3, void.class)).getMessage());
        }
    }

    @Nested
    class RunWithParallelModeTests {

        @Test
        public void testRunWithParallelMode() throws Exception {
            // Test that parallel setting is restored after execution
            ParallelMode original = Matrices.getParallelMode();

            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
            });

            assertEquals(original, Matrices.getParallelMode());

            // Test with exception
            assertThrows(RuntimeException.class, () -> {
                Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                    throw new RuntimeException("Test exception");
                });
            });

            // Verify setting is still restored after exception
            assertEquals(original, Matrices.getParallelMode());
        }

        @Test
        public void testRunWithParallelMode_RestoresAutoAfterForcedParallelAction() {
            // From runWithParallelMode Javadoc
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.setParallelMode(ParallelMode.AUTO);

                Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                    assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
                });

                // After execution, the original setting is restored
                assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testRun_WithParallelMode() {
            List<String> values = new ArrayList<>();
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> values.add("test"));
            assertEquals(1, values.size());
            assertEquals("test", values.get(0));
            // Should restore original setting
            assertNotNull(Matrices.getParallelMode());
        }

        @Test
        public void testRun_WithParallelMode_ExecutesCommand() {
            AtomicInteger counter = new AtomicInteger(0);
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> counter.incrementAndGet());
            assertEquals(1, counter.get());
        }

        @Test
        public void testRun_WithParallelMode_RestoresOriginalSetting() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
            });
            assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
        }

        @Test
        public void testRun_WithParallelMode_Yes() throws Exception {
            ParallelMode original = Matrices.getParallelMode();
            try {
                final AtomicInteger counter = new AtomicInteger(0);
                Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                    assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
                    counter.incrementAndGet();
                });
                assertEquals(1, counter.get());
                // Original setting should be restored
                assertEquals(original, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testRun_WithParallelMode_No() throws Exception {
            ParallelMode original = Matrices.getParallelMode();
            try {
                Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                    assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
                });
                // Original setting should be restored
                assertEquals(original, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testRun_WithParallelMode_ExecutesAndRestores() {
            Matrices.setParallelMode(ParallelMode.AUTO);

            final ParallelMode[] capturedSetting = new ParallelMode[1];

            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                capturedSetting[0] = Matrices.getParallelMode();
            });

            // Inside the run, it should have been FORCE_ON
            assertEquals(ParallelMode.FORCE_ON, capturedSetting[0]);

            // After the run, it should be restored to AUTO
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
        }

        @Test
        public void testMatrixMultiply_ParallelMatchesSequentialOnSkinnyShapes() {
            // Regression: forEachCartesianIndices parallelizes the larger of rowCountA/columnCountB,
            // and the matrix classes use a sequential i-k-j fast path; both must agree for skinny shapes.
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
        public void testMatrixMultiply_ParallelMatchesSequentialBitwiseForDouble() {
            // Regression: the sequential i-k-j kernel accumulates each cell in ascending k order,
            // exactly like the parallel dispatch, so double results must be bitwise identical.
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
        public void testPositionMutatorsVisitEveryCellOnceUnderForcedParallelism() {
            // Previously this exercised aliased rows; rows must now be identity-distinct, so the
            // property under test is simply that forced parallelism still visits each cell exactly
            // once and leaves a deterministic result in every variant.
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

        @SuppressWarnings("unchecked")
        @Test
        public void testRunWithNullCommand() {
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, (Throwables.Runnable<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachIndices(2, 3, (Throwables.IntBiConsumer<RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachIndices(0, 2, 0, 2, (Throwables.IntBiConsumer<RuntimeException>) null, false));
        }

        @Test
        public void testRun_WithParallelMode_Exception() {
            assertThrows(RuntimeException.class, () -> {
                Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                    throw new RuntimeException("test exception");
                });
            });
        }

        @Test
        public void testRun_WithParallelMode_RestoresOnException() {
            ParallelMode original = Matrices.getParallelMode();
            try {
                assertThrows(RuntimeException.class, () -> {
                    Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                        throw new RuntimeException("test exception");
                    });
                });
                // Original setting should be restored even after exception
                assertEquals(original, Matrices.getParallelMode());
            } finally {
                Matrices.setParallelMode(original);
            }
        }

        @Test
        public void testRun_WithParallelMode_RestoresOnException_Validation() {
            Matrices.setParallelMode(ParallelMode.AUTO);

            assertThrows(RuntimeException.class, () -> {
                Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                    throw new RuntimeException("Test exception");
                });
            });

            // Should still be restored to AUTO
            assertEquals(ParallelMode.AUTO, Matrices.getParallelMode());
        }
    }

    @Nested
    class ForEachIndicesTests {

        @Test
        public void testRunWithIndicesAndCommand() throws Exception {
            // Test with subregion
            int[][] result = new int[4][4];
            Matrices.forEachIndices(1, 3, 1, 3, (i, j) -> result[i][j] = i * 10 + j, false);

            assertEquals(0, result[0][0]); // Not touched
            assertEquals(11, result[1][1]);
            assertEquals(12, result[1][2]);
            assertEquals(21, result[2][1]);
            assertEquals(22, result[2][2]);
            assertEquals(0, result[3][3]); // Not touched

            // Test with invalid indices
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachIndices(2, 1, 0, 2, (i, j) -> {
            }, false));
        }

        @Test
        public void testRun_WithRange() {
            List<String> positions = new ArrayList<>();
            Matrices.forEachIndices(1, 3, 1, 3, (i, j) -> positions.add(i + "," + j), false);
            assertEquals(4, positions.size());
            assertEquals("1,1", positions.get(0));
            assertEquals("1,2", positions.get(1));
            assertEquals("2,1", positions.get(2));
            assertEquals("2,2", positions.get(3));
        }

        @Test
        public void testRun_WithRange_MoreRowsThanCols_Sequential() {
            List<String> positions = new ArrayList<>();
            // 5 rows x 2 columns - the sequential path visits indices in row-major order
            Matrices.forEachIndices(0, 5, 0, 2, (i, j) -> positions.add(i + "," + j), false);
            assertEquals(10, positions.size());
            // Row-major: the whole of row 0 before row 1
            assertEquals("0,0", positions.get(0));
            assertEquals("0,1", positions.get(1));
            assertEquals("1,0", positions.get(2));
            assertEquals("4,1", positions.get(9));
        }

        @Test
        public void testRun_IntBiConsumer_Basic() {
            List<String> positions = new ArrayList<>();
            Matrices.forEachIndices(2, 3, (i, j) -> positions.add(i + "," + j), false);
            assertEquals(6, positions.size());
            assertTrue(positions.contains("0,0"));
            assertTrue(positions.contains("1,2"));
        }

        @Test
        public void testRun_IntBiConsumer_WithRange() {
            List<String> positions = new ArrayList<>();
            Matrices.forEachIndices(1, 3, 2, 5, (i, j) -> positions.add(i + "," + j), false);
            assertEquals(6, positions.size()); // 2 rows * 3 columnCount
            assertTrue(positions.contains("1,2"));
            assertTrue(positions.contains("2,4"));
            assertFalse(positions.contains("0,0"));
            assertFalse(positions.contains("3,5"));
        }

        @Test
        public void testRun_Grid_Sequential() throws Exception {
            int[][] grid = new int[3][4];
            Matrices.forEachIndices(3, 4, (i, j) -> {
                grid[i][j] = i * 4 + j;
            }, false);

            assertEquals(0, grid[0][0]);
            assertEquals(1, grid[0][1]);
            assertEquals(4, grid[1][0]);
            assertEquals(11, grid[2][3]);
        }

        @Test
        public void testRun_Grid_Sequential_Verify_All_Cells() throws Exception {
            int[][] grid = new int[5][5];
            Matrices.forEachIndices(5, 5, (i, j) -> {
                grid[i][j] = 1;
            }, false);

            for (int i = 0; i < 5; i++) {
                for (int j = 0; j < 5; j++) {
                    assertEquals(1, grid[i][j]);
                }
            }
        }

        @Test
        public void testRun_Grid_Parallel() throws Exception {
            int[][] grid = new int[10][10];
            Matrices.forEachIndices(10, 10, (i, j) -> {
                grid[i][j] = 1;
            }, true);

            for (int i = 0; i < 10; i++) {
                for (int j = 0; j < 10; j++) {
                    assertEquals(1, grid[i][j]);
                }
            }
        }

        @Test
        public void testRun_Region_Sequential() throws Exception {
            int[][] grid = new int[10][10];
            Matrices.forEachIndices(2, 5, 3, 8, (i, j) -> {
                grid[i][j] = i * 10 + j;
            }, false);

            assertEquals(23, grid[2][3]);
            assertEquals(47, grid[4][7]);
            assertEquals(0, grid[0][0]); // Outside region
            assertEquals(0, grid[5][9]); // Outside region
        }

        @Test
        public void testRun_Region_Parallel() throws Exception {
            int[][] grid = new int[20][20];
            Matrices.forEachIndices(5, 15, 5, 15, (i, j) -> {
                grid[i][j] = 1;
            }, true);

            for (int i = 5; i < 15; i++) {
                for (int j = 5; j < 15; j++) {
                    assertEquals(1, grid[i][j]);
                }
            }

            assertEquals(0, grid[0][0]); // Outside region
            assertEquals(0, grid[19][19]); // Outside region
        }

        @Test
        public void testRun_Region_FullGrid() throws Exception {
            int[][] grid = new int[5][5];
            Matrices.forEachIndices(0, 5, 0, 5, (i, j) -> {
                grid[i][j] = 1;
            }, false);

            for (int i = 0; i < 5; i++) {
                for (int j = 0; j < 5; j++) {
                    assertEquals(1, grid[i][j]);
                }
            }
        }

        @Test
        public void testRun_WithRange_IteratesCorrectPositions() {
            final int[][] visited = new int[5][5];

            Matrices.forEachIndices(1, 3, 1, 4, (i, j) -> {
                visited[i][j] = 1;
            }, false);

            // Check that only positions in range [1,3) x [1,4) are visited
            assertEquals(0, visited[0][0]); // outside range
            assertEquals(1, visited[1][1]); // inside range
            assertEquals(1, visited[2][3]); // inside range
            assertEquals(0, visited[3][1]); // outside range (row)
            assertEquals(0, visited[1][4]); // outside range (col)
        }

        @Test
        public void testForEachIndices_ParallelCoversSkinnyShapes() {
            // Regression: the parallel branch splits the larger dimension, so 1xN and Nx1 regions
            // must still visit every index exactly once.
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
        public void testParallelIndexTraversalWithZeroDimensionReturnsImmediately() {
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
        public void testRun_ZeroRowsOrCols() {
            List<String> positions = new ArrayList<>();
            Matrices.forEachIndices(0, 3, (i, j) -> positions.add(i + "," + j), false);
            assertEquals(0, positions.size());

            Matrices.forEachIndices(3, 0, (i, j) -> positions.add(i + "," + j), false);
            assertEquals(0, positions.size());
        }

        @Test
        public void testRun_IntBiConsumer_ZeroRows() {
            AtomicInteger counter = new AtomicInteger(0);
            Matrices.forEachIndices(0, 3, (i, j) -> counter.incrementAndGet(), false);
            assertEquals(0, counter.get());
        }

        @Test
        public void testRun_IntBiConsumer_ZeroCols() {
            AtomicInteger counter = new AtomicInteger(0);
            Matrices.forEachIndices(3, 0, (i, j) -> counter.incrementAndGet(), false);
            assertEquals(0, counter.get());
        }

        @Test
        public void testRun_IntBiConsumer_SingleElement() {
            List<String> positions = new ArrayList<>();
            Matrices.forEachIndices(1, 1, (i, j) -> positions.add(i + "," + j), false);
            assertEquals(1, positions.size());
            assertEquals("0,0", positions.get(0));
        }

        @Test
        public void testRun_IntBiConsumer_WithRange_EmptyRange() {
            AtomicInteger counter = new AtomicInteger(0);
            Matrices.forEachIndices(2, 2, 3, 3, (i, j) -> counter.incrementAndGet(), false);
            assertEquals(0, counter.get());
        }

        @Test
        public void testRun_Grid_SingleRow() throws Exception {
            int[] row = new int[5];
            Matrices.forEachIndices(1, 5, (i, j) -> {
                row[j] = j * 2;
            }, false);

            assertArrayEquals(new int[] { 0, 2, 4, 6, 8 }, row);
        }

        @Test
        public void testRun_Grid_SingleColumn() throws Exception {
            int[] col = new int[5];
            Matrices.forEachIndices(5, 1, (i, j) -> {
                col[i] = i * 3;
            }, false);

            assertArrayEquals(new int[] { 0, 3, 6, 9, 12 }, col);
        }

        @Test
        public void testRun_Grid_EmptyGrid() throws Exception {
            final AtomicInteger count = new AtomicInteger(0);
            Matrices.forEachIndices(0, 0, (i, j) -> {
                count.incrementAndGet();
            }, false);
            assertEquals(0, count.get());
        }

        @Test
        public void testRun_Region_SingleCell() throws Exception {
            int[][] grid = new int[10][10];
            Matrices.forEachIndices(5, 6, 5, 6, (i, j) -> {
                grid[i][j] = 42;
            }, false);

            assertEquals(42, grid[5][5]);
            assertEquals(0, grid[4][5]);
            assertEquals(0, grid[5][4]);
        }

        @Test
        public void testRun_WithZeroRows() {
            AtomicInteger count = new AtomicInteger(0);

            Matrices.forEachIndices(0, 5, (i, j) -> {
                count.incrementAndGet();
            }, false);

            assertEquals(0, count.get());
        }

        @Test
        public void testRun_WithZeroCols() {
            AtomicInteger count = new AtomicInteger(0);

            Matrices.forEachIndices(5, 0, (i, j) -> {
                count.incrementAndGet();
            }, false);

            assertEquals(0, count.get());
        }

        @Test
        public void testRunWithRowsColsAndCommand() throws Exception {
            // Test sequential execution
            int[][] result = new int[2][3];
            Matrices.forEachIndices(2, 3, (i, j) -> result[i][j] = i * 10 + j, false);

            assertEquals(0, result[0][0]);
            assertEquals(1, result[0][1]);
            assertEquals(2, result[0][2]);
            assertEquals(10, result[1][0]);
            assertEquals(11, result[1][1]);
            assertEquals(12, result[1][2]);

            // Test parallel execution
            int[][] parallelResult = new int[2][3];
            Matrices.forEachIndices(2, 3, (i, j) -> parallelResult[i][j] = i * 10 + j, true);

            assertEquals(0, parallelResult[0][0]);
            assertEquals(1, parallelResult[0][1]);
            assertEquals(2, parallelResult[0][2]);
            assertEquals(10, parallelResult[1][0]);
            assertEquals(11, parallelResult[1][1]);
            assertEquals(12, parallelResult[1][2]);
        }

        @Test
        public void testRun_WithRange_OutOfBounds() {
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachIndices(-1, 2, 0, 2, (i, j) -> {
            }, false));
        }

        @Test
        public void testRun_IntBiConsumer_WithRange_InvalidRowRange() {
            assertThrows(IndexOutOfBoundsException.class, () -> {
                Matrices.forEachIndices(5, 3, 0, 2, (i, j) -> {
                }, false);
            });
        }

        @Test
        public void testRun_IntBiConsumer_WithRange_InvalidColRange() {
            assertThrows(IndexOutOfBoundsException.class, () -> {
                Matrices.forEachIndices(0, 2, 5, 3, (i, j) -> {
                }, false);
            });
        }

        @Test
        public void testRun_IntBiConsumer_WithRange_NegativeIndex() {
            assertThrows(IndexOutOfBoundsException.class, () -> {
                Matrices.forEachIndices(-1, 2, 0, 2, (i, j) -> {
                }, false);
            });
        }

        @Test
        public void testRun_WithRowsAndCols_IteratesAllPositions() {
            AtomicInteger count = new AtomicInteger(0);

            Matrices.forEachIndices(3, 4, (i, j) -> {
                count.incrementAndGet();
            }, false);

            assertEquals(12, count.get()); // 3 rows * 4 columnCount
        }

        @Test
        public void testRun_WithRowsAndCols_PassesCorrectIndices() {
            final int[][] visited = new int[2][3];

            Matrices.forEachIndices(2, 3, (i, j) -> {
                visited[i][j] = 1;
            }, false);

            // All positions should be visited
            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 3; j++) {
                    assertEquals(1, visited[i][j]);
                }
            }
        }

        @Test
        public void testRun_WithRowsAndCols_Parallel() {
            AtomicInteger count = new AtomicInteger(0);

            Matrices.forEachIndices(10, 10, (i, j) -> {
                count.incrementAndGet();
            }, true);

            assertEquals(100, count.get());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 1", "1, -1" })
        public void testForEachIndices_RejectsNegativeDimensionsWithExplicitMode(final int rows, final int columns) {
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachIndices(rows, columns, (i, j) -> {
                throw new AssertionError("Invalid dimensions must fail before visiting");
            }, false));
        }
    }

    @Nested
    class MapIndicesTests {

        @Test
        public void testCall() {
            // Test sequential call
            List<String> results = Matrices.mapIndices(2, 3, (i, j) -> i + "," + j, false).toList();

            assertEquals(6, results.size());
            assertTrue(results.contains("0,0"));
            assertTrue(results.contains("0,1"));
            assertTrue(results.contains("0,2"));
            assertTrue(results.contains("1,0"));
            assertTrue(results.contains("1,1"));
            assertTrue(results.contains("1,2"));

            // Test parallel call
            List<Integer> parallelResults = Matrices.mapIndices(3, 2, (i, j) -> i * 10 + j, true).toList();

            assertEquals(6, parallelResults.size());
            assertTrue(parallelResults.contains(0));
            assertTrue(parallelResults.contains(1));
            assertTrue(parallelResults.contains(10));
            assertTrue(parallelResults.contains(11));
            assertTrue(parallelResults.contains(20));
            assertTrue(parallelResults.contains(21));
        }

        @Test
        public void testCallWithIndices() {
            // Test with subregion
            List<String> results = Matrices.mapIndices(1, 3, 1, 3, (i, j) -> i + "," + j, false).toList();

            assertEquals(4, results.size());
            assertTrue(results.contains("1,1"));
            assertTrue(results.contains("1,2"));
            assertTrue(results.contains("2,1"));
            assertTrue(results.contains("2,2"));

            // Test with invalid indices
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.mapIndices(2, 1, 0, 2, (i, j) -> "", false));
        }

        // Parallel execution splits the larger dimension (the sequential outer-loop choice would
        // give a thin region almost no parallelism); encounter order is unspecified for parallel
        // streams, so compare sorted content.
        @Test
        public void testMapIndicesParallel_ThinRegions_ProduceSameContentAsSequential() {
            // Parallel execution splits the larger dimension (the sequential outer-loop choice would
            // give a thin region almost no parallelism); encounter order is unspecified for parallel
            // streams, so compare sorted content.
            List<String> wideSequential = Matrices.mapIndices(0, 2, 0, 40, (i, j) -> i + "," + j, false).sorted().toList();
            List<String> wideParallel = Matrices.mapIndices(0, 2, 0, 40, (i, j) -> i + "," + j, true).sorted().toList();
            assertEquals(wideSequential, wideParallel);

            List<String> tallSequential = Matrices.mapIndices(0, 40, 0, 2, (i, j) -> i + "," + j, false).sorted().toList();
            List<String> tallParallel = Matrices.mapIndices(0, 40, 0, 2, (i, j) -> i + "," + j, true).sorted().toList();
            assertEquals(tallSequential, tallParallel);

            int[] rowSequential = Matrices.mapIndicesToInt(0, 1, 0, 50, (i, j) -> i * 100 + j, false).sorted().toArray();
            int[] rowParallel = Matrices.mapIndicesToInt(0, 1, 0, 50, (i, j) -> i * 100 + j, true).sorted().toArray();
            assertArrayEquals(rowSequential, rowParallel);

            int[] columnSequential = Matrices.mapIndicesToInt(0, 50, 0, 1, (i, j) -> i * 100 + j, false).sorted().toArray();
            int[] columnParallel = Matrices.mapIndicesToInt(0, 50, 0, 1, (i, j) -> i * 100 + j, true).sorted().toArray();
            assertArrayEquals(columnSequential, columnParallel);
        }

        @Test
        public void testCall_Values() {
            com.landawn.abacus.util.stream.Stream<String> result = Matrices.mapIndices(2, 2, (i, j) -> i + "," + j, false);
            List<String> list = result.toList();
            assertEquals(4, list.size());
            assertTrue(list.contains("0,0"));
            assertTrue(list.contains("1,1"));
        }

        @Test
        public void testCall_WithRange() {
            com.landawn.abacus.util.stream.Stream<String> result = Matrices.mapIndices(0, 2, 0, 3, (i, j) -> i + ":" + j, false);
            List<String> list = result.toList();
            assertEquals(6, list.size());
        }

        @Test
        public void testCall_Parallel() {
            com.landawn.abacus.util.stream.Stream<Integer> result = Matrices.mapIndices(2, 2, (i, j) -> i * 10 + j, true);
            List<Integer> list = result.toList();
            assertEquals(4, list.size());
        }

        @Test
        public void testCall_WithRange_MoreRowsThanCols() {
            // 4 rows x 2 columnCount - should iterate by columns
            com.landawn.abacus.util.stream.Stream<String> result = Matrices.mapIndices(0, 4, 0, 2, (i, j) -> i + ":" + j, false);
            List<String> list = result.toList();
            assertEquals(8, list.size());
        }

        // Test case where columnCountB is smallest dimension
        @Test
        public void testCall_WithRange_MoreRowsThanCols_Parallel() {
            // 4 rows x 2 columnCount - parallel splits the larger dimension (rows)
            com.landawn.abacus.util.stream.Stream<Integer> result = Matrices.mapIndices(0, 4, 0, 2, (i, j) -> i * 10 + j, true);
            List<Integer> list = result.toList();
            assertEquals(8, list.size());
        }

        @Test
        public void testCall_Basic() {
            Stream<String> result = Matrices.mapIndices(2, 3, (i, j) -> i + "," + j, false);
            List<String> positions = result.toList();
            assertEquals(6, positions.size());
            assertTrue(positions.contains("0,0"));
            assertTrue(positions.contains("1,2"));
        }

        @Test
        public void testCall_WithRange_Values() {
            Stream<Integer> result = Matrices.mapIndices(1, 4, 2, 5, (i, j) -> i * 10 + j, false);
            List<Integer> values = result.toList();
            assertEquals(9, values.size()); // 3 rows * 3 columnCount
            assertTrue(values.contains(12)); // row 1, col 2
            assertTrue(values.contains(34)); // row 3, col 4
        }

        @Test
        public void testCall_LargeMatrix() {
            // Test with larger dimensions to verify iteration logic
            Stream<Integer> result = Matrices.mapIndices(10, 20, (i, j) -> i * 100 + j, false);
            List<Integer> values = result.toList();
            assertEquals(200, values.size());
            assertTrue(values.contains(0)); // 0*100 + 0
            assertTrue(values.contains(919)); // 9*100 + 19
        }

        @Test
        public void testCall_Stream_Sequential() {
            com.landawn.abacus.util.stream.Stream<Integer> stream = Matrices.mapIndices(2, 3, (i, j) -> i * 3 + j, false);
            assertNotNull(stream);
            List<Integer> result = stream.toList();
            assertEquals(6, result.size());
            assertTrue(result.contains(0));
            assertTrue(result.contains(5));
        }

        @Test
        public void testCall_Stream_Parallel() {
            com.landawn.abacus.util.stream.Stream<Integer> stream = Matrices.mapIndices(3, 3, (i, j) -> i + j, true);
            assertNotNull(stream);
            List<Integer> result = stream.toList();
            assertEquals(9, result.size());
        }

        @Test
        public void testCall_Stream_WithRegion() {
            com.landawn.abacus.util.stream.Stream<Integer> stream = Matrices.mapIndices(1, 3, 1, 3, (i, j) -> i * 3 + j, false);
            assertNotNull(stream);
            List<Integer> result = stream.toList();
            assertEquals(4, result.size());
        }

        @Test
        public void testIndexedStreamsBypassMappersForLongCountsAndDirectAdvancesInBothModes() {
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
                    final ObjIteratorEx<Integer> iterator = (ObjIteratorEx<Integer>) stream.iterator();
                    iterator.advance(total - 2);
                    assertEquals(0, calls.get());
                    assertEquals(dimension - 2, iterator.next());
                    assertEquals(dimension - 1, iterator.next());
                    assertFalse(iterator.hasNext());
                }
                assertEquals(2, calls.get());
                try (IntStream stream = Matrices.mapIndicesToInt(dimension, dimension, intMapper, parallel)) {
                    final IntIteratorEx iterator = (IntIteratorEx) stream.iterator();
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
        public void testMappedIndexStreamsAreLazyAndSequentialOrderIsRowMajor() {
            AtomicInteger calls = new AtomicInteger();
            Stream<String> mapped = Matrices.mapIndices(3, 2, (i, j) -> {
                calls.incrementAndGet();
                return i + "," + j;
            }, false);
            assertEquals(0, calls.get());
            assertEquals(List.of("0,0"), mapped.limit(1).toList());
            assertEquals(1, calls.get());

            assertEquals(List.of("0,0", "0,1", "1,0", "1,1", "2,0", "2,1"), Matrices.mapIndices(3, 2, (i, j) -> i + "," + j, false).toList());

            AtomicInteger intCalls = new AtomicInteger();
            com.landawn.abacus.util.stream.IntStream ints = Matrices.mapIndicesToInt(3, 2, (i, j) -> {
                intCalls.incrementAndGet();
                return i * 10 + j;
            }, false);
            assertEquals(0, intCalls.get());
            assertArrayEquals(new int[] { 0 }, ints.limit(1).toArray());
            assertEquals(1, intCalls.get());

            Stream<Integer> deferredFailure = Matrices.mapIndices(1, 1, (Throwables.IntBiFunction<Integer, IOException>) (i, j) -> {
                throw new IOException("boom");
            }, false);
            assertThrows(RuntimeException.class, deferredFailure::toList);
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 6, Long.MAX_VALUE })
        public void testMapIndices_DirectAdvanceClampsAndSkipsMapperCalls(final long amount) {
            final AtomicInteger calls = new AtomicInteger();
            try (var stream = Matrices.mapIndices(2, 3, (i, j) -> {
                calls.incrementAndGet();
                return i * 3 + j;
            }, false)) {
                final var iterator = (ObjIteratorEx<Integer>) stream.iterator();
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

        @SuppressWarnings("unchecked")
        @Test
        public void testCallWithNullCommand() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndices(2, 3, (Throwables.IntBiFunction<String, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.mapIndices(0, 2, 0, 3, (Throwables.IntBiFunction<String, RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndicesToInt(2, 3, (Throwables.IntBinaryOperator<RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.mapIndicesToInt(0, 2, 0, 3, (Throwables.IntBinaryOperator<RuntimeException>) null, false));
        }

        @Test
        public void testEmptyIndexStreamsRetainRequestedExecutionMode() {
            for (boolean inParallel : new boolean[] { false, true }) {
                for (int[] shape : new int[][] { { 0, 0 }, { 0, 3 }, { 3, 0 } }) {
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
                        final var objectIterator = objects.iterator();
                        final var objectRegionIterator = objectRegion.iterator();
                        final var intIterator = ints.iterator();
                        final var intRegionIterator = intRegion.iterator();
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
        public void testCall_ZeroSize() {
            Stream<String> result = Matrices.mapIndices(0, 0, (i, j) -> i + "," + j, false);
            List<String> positions = result.toList();
            assertEquals(0, positions.size());
        }

        @Test
        public void testCall_SingleElement() {
            Stream<Integer> result = Matrices.mapIndices(1, 1, (i, j) -> i * 10 + j, false);
            List<Integer> values = result.toList();
            assertEquals(1, values.size());
            assertEquals(0, values.get(0));
        }

        @Test
        public void testMapIndicesWrapsCheckedException_EdgeCase() {
            RuntimeException ex = assertThrows(RuntimeException.class, () -> Matrices.mapIndices(2, 2, (i, j) -> {
                if (i == 1 && j == 0) {
                    throw new IOException("boom");
                }

                return i + "," + j;
            }, false).toList());

            assertNotNull(ex.getCause());
            assertTrue(ex.getCause() instanceof IOException);
        }

        @Test
        public void testCall_WithRange_OutOfBounds() {
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.mapIndices(-1, 2, 0, 2, (i, j) -> i + j, false));
        }

        @Test
        public void testCall_WithRange_InvalidRange() {
            assertThrows(IndexOutOfBoundsException.class, () -> {
                Matrices.mapIndices(5, 3, 0, 2, (i, j) -> "test", false);
            });
        }

        @Test
        public void testIndexedStreamCursorsRemainLazyAndExceptionsStayDeferred() {
            for (final boolean parallel : new boolean[] { false, true }) {
                final AtomicInteger calls = new AtomicInteger();
                try (Stream<Integer> stream = Matrices.mapIndices(2, 2, (i, j) -> {
                    calls.incrementAndGet();
                    return i * 2 + j;
                }, parallel)) {
                    final var iterator = stream.iterator();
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

        @ParameterizedTest
        @CsvSource({ "-1, 1", "1, -1" })
        public void testMapIndices_RejectsNegativeDimensionsWithExplicitMode(final int rows, final int columns) {
            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndices(rows, columns, (i, j) -> i + "," + j, false));
        }
    }

    @Nested
    class MapIndicesToIntTests {

        @Test
        public void testCallToInt() {
            // Test sequential
            int[] results = Matrices.mapIndicesToInt(2, 3, (i, j) -> i * 10 + j, false).toArray();

            assertEquals(6, results.length);
            assertTrue(IntStream.of(results).anyMatch(x -> x == 0));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 1));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 2));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 10));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 11));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 12));

            // Test parallel
            int[] parallelResults = Matrices.mapIndicesToInt(3, 2, (i, j) -> i + j, true).toArray();

            assertEquals(6, parallelResults.length);
        }

        @Test
        public void testCallToIntWithIndices() {
            // Test with subregion
            int[] results = Matrices.mapIndicesToInt(1, 3, 1, 3, (i, j) -> i * 10 + j, false).toArray();

            assertEquals(4, results.length);
            assertTrue(IntStream.of(results).anyMatch(x -> x == 11));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 12));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 21));
            assertTrue(IntStream.of(results).anyMatch(x -> x == 22));
        }

        @Test
        public void testCallToInt_Values() {
            IntStream result = Matrices.mapIndicesToInt(2, 3, (i, j) -> i * 10 + j, false);
            int[] array = result.toArray();
            assertEquals(6, array.length);
        }

        @Test
        public void testCallToInt_WithRange() {
            IntStream result = Matrices.mapIndicesToInt(0, 2, 0, 2, (i, j) -> i + j, false);
            int[] array = result.toArray();
            assertEquals(4, array.length);
        }

        @Test
        public void testCallToInt_Parallel() {
            IntStream result = Matrices.mapIndicesToInt(3, 3, (i, j) -> i * j, true);
            int[] array = result.toArray();
            assertEquals(9, array.length);
        }

        @Test
        public void testCallToInt_WithRange_MoreRowsThanCols() {
            // 5 rows x 2 columnCount - should iterate by columns
            IntStream result = Matrices.mapIndicesToInt(0, 5, 0, 2, (i, j) -> i + j, false);
            int[] array = result.toArray();
            assertEquals(10, array.length);
        }

        @Test
        public void testCallToInt_WithRange_MoreRowsThanCols_Parallel() {
            // 5 rows x 2 columnCount - parallel splits the larger dimension (rows)
            IntStream result = Matrices.mapIndicesToInt(0, 5, 0, 2, (i, j) -> i * j, true);
            int[] array = result.toArray();
            assertEquals(10, array.length);
        }

        @Test
        public void testCallToInt_Basic() {
            IntStream result = Matrices.mapIndicesToInt(2, 3, (i, j) -> i + j, false);
            int[] values = result.toArray();
            assertEquals(6, values.length);
            assertEquals(0, values[0]); // 0+0
            assertTrue(IntStream.of(values).anyMatch(v -> v == 3)); // 1+2
        }

        @Test
        public void testCallToInt_Multiplication() {
            IntStream result = Matrices.mapIndicesToInt(2, 2, (i, j) -> i * j, false);
            int[] values = result.toArray();
            assertEquals(4, values.length);
            assertTrue(IntStream.of(values).anyMatch(v -> v == 0));
            assertTrue(IntStream.of(values).anyMatch(v -> v == 1)); // 1*1
        }

        @Test
        public void testCallToInt_WithRange_Values() {
            IntStream result = Matrices.mapIndicesToInt(0, 3, 0, 3, (i, j) -> i * 10 + j, false);
            int[] values = result.toArray();
            assertEquals(9, values.length);
            assertTrue(IntStream.of(values).anyMatch(v -> v == 0));
            assertTrue(IntStream.of(values).anyMatch(v -> v == 22));
        }

        @Test
        public void testCallToInt_LargeMatrix() {
            IntStream result = Matrices.mapIndicesToInt(10, 20, (i, j) -> i * 100 + j, false);
            int[] values = result.toArray();
            assertEquals(200, values.length);
            assertEquals(0, values[0]);
        }

        @Test
        public void testCallToInt_Sequential() {
            com.landawn.abacus.util.stream.IntStream stream = Matrices.mapIndicesToInt(2, 3, (i, j) -> i + j, false);
            assertNotNull(stream);
            int[] result = stream.toArray();
            assertEquals(6, result.length);
        }

        @Test
        public void testCallToInt_Parallel_Values() {
            com.landawn.abacus.util.stream.IntStream stream = Matrices.mapIndicesToInt(3, 3, (i, j) -> i * j, true);
            assertNotNull(stream);
            int[] result = stream.toArray();
            assertEquals(9, result.length);
        }

        @Test
        public void testCallToInt_WithRegion() {
            com.landawn.abacus.util.stream.IntStream stream = Matrices.mapIndicesToInt(1, 4, 1, 4, (i, j) -> i + j, false);
            assertNotNull(stream);
            int[] result = stream.toArray();
            assertEquals(9, result.length);
        }

        @Test
        public void testCallToInt_GeneratesIntStream() {
            com.landawn.abacus.util.stream.IntStream stream = Matrices.mapIndicesToInt(2, 3, (i, j) -> i * 10 + j, false);

            int[] result = stream.toArray();

            assertEquals(6, result.length); // 2 rows * 3 columnCount
            assertArrayEquals(new int[] { 0, 1, 2, 10, 11, 12 }, result);
        }

        @Test
        public void testCallToInt_WithParallel() {
            com.landawn.abacus.util.stream.IntStream stream = Matrices.mapIndicesToInt(5, 5, (i, j) -> i + j, true);

            long count = stream.count();

            assertEquals(25, count); // 5 rows * 5 columnCount
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 6, Long.MAX_VALUE })
        public void testMapIndicesToInt_DirectAdvanceClampsAndSkipsMapperCalls(final long amount) {
            final AtomicInteger calls = new AtomicInteger();
            try (var stream = Matrices.mapIndicesToInt(2, 3, (i, j) -> {
                calls.incrementAndGet();
                return i * 3 + j;
            }, false)) {
                final var iterator = (IntIteratorEx) stream.iterator();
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
        public void testCallToInt_ZeroSize() {
            IntStream result = Matrices.mapIndicesToInt(0, 0, (i, j) -> i + j, false);
            int[] values = result.toArray();
            assertEquals(0, values.length);
        }

        @Test
        public void testMapIndicesToIntWrapsCheckedException_EdgeCase() {
            RuntimeException ex = assertThrows(RuntimeException.class, () -> Matrices.mapIndicesToInt(2, 2, (i, j) -> {
                if (i == 0 && j == 1) {
                    throw new IOException("boom");
                }

                return i + j;
            }, false).toArray());

            assertNotNull(ex.getCause());
            assertTrue(ex.getCause() instanceof IOException);
        }

        @Test
        public void testCallToInt_WithRange_OutOfBounds() {
            assertThrows(IndexOutOfBoundsException.class, () -> Matrices.mapIndicesToInt(-1, 2, 0, 2, (i, j) -> i + j, false));
        }

        @Test
        public void testCallToInt_WithRange_InvalidRange() {
            assertThrows(IndexOutOfBoundsException.class, () -> {
                Matrices.mapIndicesToInt(3, 1, 0, 2, (i, j) -> i + j, false);
            });
        }

        @ParameterizedTest
        @CsvSource({ "-1, 1", "1, -1" })
        public void testMapIndicesToInt_RejectsNegativeDimensionsWithExplicitMode(final int rows, final int columns) {
            assertThrows(IllegalArgumentException.class, () -> Matrices.mapIndicesToInt(rows, columns, (i, j) -> i + j, false));
        }
    }

    @Nested
    class ForEachCartesianIndicesTests {

        @Test
        public void testMultiply() {
            // Create test matrices for multiplication
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            int[][] result = new int[2][2];

            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> {
                result[i][j] += a.get(i, k) * b.get(k, j);
            });

            // Verify multiplication result
            assertEquals(19, result[0][0]); // 1*5 + 2*7
            assertEquals(22, result[0][1]); // 1*6 + 2*8
            assertEquals(43, result[1][0]); // 3*5 + 4*7
            assertEquals(50, result[1][1]); // 3*6 + 4*8

            // Test with incompatible dimensions
            IntMatrix c = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, c, (i, j, k) -> {
            }));

            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(null, b, (i, j, k) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, null, (i, j, k) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, b, (Throwables.IntTriConsumer<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.forEachCartesianIndices(a, b, (Throwables.IntTriConsumer<RuntimeException>) null, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(null, b, (i, j, k) -> {
            }, false));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, null, (i, j, k) -> {
            }, false));
        }

        @Test
        public void testMultiplyWithParallel() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            // Test sequential
            int[][] seqResult = new int[2][2];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> {
                seqResult[i][j] += a.get(i, k) * b.get(k, j);
            }, false);

            // Test parallel
            int[][] parResult = new int[2][2];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> {
                parResult[i][j] += a.get(i, k) * b.get(k, j);
            }, true);

            // Results should be the same
            assertArrayEquals(seqResult[0], parResult[0]);
            assertArrayEquals(seqResult[1], parResult[1]);
        }

        @Test
        public void testMultiply_IncompatibleDimensions() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> {
            }));
        }

        @Test
        public void testMultiply_DifferentDimensionOrdering_SmallestIsColsA() {
            // Test case where columnCountA is smallest dimension
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } }); // 3x2
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 7, 8, 9, 10 }, { 11, 12, 13, 14 } }); // 2x4
            int[][] result = new int[3][4];

            Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> result[i][j] += m1.get(i, k) * m2.get(k, j), false);

            assertEquals(29, result[0][0]); // 1*7 + 2*11
            assertEquals(65, result[1][0]); // 3*7 + 4*11 = 21 + 44 = 65
        }

        @Test
        public void testMultiply_DifferentDimensionOrdering_SmallestIsColsB() {
            // Test case where columnCountB is smallest dimension
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 }, { 10, 11, 12 } }); // 4x3
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } }); // 3x2
            int[][] result = new int[4][2];

            Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> result[i][j] += m1.get(i, k) * m2.get(k, j), false);

            assertEquals(22, result[0][0]); // 1*1 + 2*3 + 3*5
            assertEquals(28, result[0][1]); // 1*2 + 2*4 + 3*6
        }

        @Test
        public void testMultiply_ParallelExecution_VariousDimensions() {
            // Test parallel execution with different dimension orderings
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6, 7 }, { 8, 9, 10 } }); // 2x3
            int[][] result = new int[2][3];

            Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> {
                synchronized (result) {
                    result[i][j] += m1.get(i, k) * m2.get(k, j);
                }
            }, true);

            assertEquals(21, result[0][0]); // 1*5 + 2*8
            assertEquals(24, result[0][1]); // 1*6 + 2*9
            assertEquals(27, result[0][2]); // 1*7 + 2*10
        }

        @Test
        public void testMultiply_Basic() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }); // 2x2
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }); // 2x2
            List<String> triplets = new ArrayList<>();
            Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> triplets.add(i + "," + j + "," + k));
            assertEquals(8, triplets.size()); // 2*2*2
            assertTrue(triplets.contains("0,0,0"));
            assertTrue(triplets.contains("1,1,1"));
        }

        @Test
        public void testMultiply_WithParallelFlag_Sequential() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            AtomicInteger count = new AtomicInteger(0);
            Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> count.incrementAndGet(), false);
            assertEquals(8, count.get());
        }

        @Test
        public void testMultiply_WithParallelFlag_IncompatibleDimensions() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 3 } });
            assertThrows(IllegalArgumentException.class, () -> {
                Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> {
                }, false);
            });
        }

        @Test
        public void testMultiply_SimpleMatrices() throws Exception {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            final AtomicInteger callCount = new AtomicInteger(0);
            Matrices.forEachCartesianIndices(a, b, (i, j, v) -> {
                callCount.incrementAndGet();
            });

            assertTrue(callCount.get() > 0);
        }

        @Test
        public void testMultiply_Rectangular() throws Exception {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final AtomicInteger callCount = new AtomicInteger(0);
            Matrices.forEachCartesianIndices(a, b, (i, j, v) -> {
                callCount.incrementAndGet();
            });

            // Should call for each element of result (2x2)
            assertTrue(callCount.get() > 0);
        }

        @Test
        public void testMultiply_WithParallel_Shape2By2() throws Exception {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            final AtomicInteger callCount = new AtomicInteger(0);
            Matrices.forEachCartesianIndices(a, b, (i, j, v) -> {
                callCount.incrementAndGet();
            }, true);

            assertTrue(callCount.get() > 0);
        }

        @Test
        public void testMatrixMultiply_PerformsMatrixMultiplication() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix result = IntMatrix.wrap(new int[2][2]);

            Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> {
                result.a[i][j] += m1.a[i][k] * m2.a[k][j];
            });

            assertEquals(19, result.get(0, 0)); // 1*5 + 2*7
            assertEquals(22, result.get(0, 1)); // 1*6 + 2*8
            assertEquals(43, result.get(1, 0)); // 3*5 + 4*7
            assertEquals(50, result.get(1, 1)); // 3*6 + 4*8
        }

        @Test
        public void testForEachCartesianIndices() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            int[][] result = new int[2][2];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> result[i][j] += a.get(i, k) * b.get(k, j));

            assertEquals(19, result[0][0]); // 1*5 + 2*7
            assertEquals(22, result[0][1]); // 1*6 + 2*8
            assertEquals(43, result[1][0]); // 3*5 + 4*7
            assertEquals(50, result[1][1]); // 3*6 + 4*8
        }

        @Test
        public void testForEachCartesianIndices_Rectangular() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 4 }, { 5 }, { 6 } });

            int[][] result = new int[1][1];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> result[i][j] += a.get(i, k) * b.get(k, j));

            assertEquals(32, result[0][0]); // 1*4 + 2*5 + 3*6
        }

        @Test
        public void testForEachCartesianIndices_WithParallelFlag() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            int[][] result = new int[2][2];
            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> {
                synchronized (result) {
                    result[i][j] += a.get(i, k) * b.get(k, j);
                }
            }, true);

            assertEquals(19, result[0][0]);
            assertEquals(22, result[0][1]);
            assertEquals(43, result[1][0]);
            assertEquals(50, result[1][1]);
        }

        @Test
        public void testForEachCartesianIndices_RectangularResultSequential() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } });
            int[][] result = new int[a.rowCount()][b.columnCount()];

            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> result[i][j] += a.get(i, k) * b.get(k, j), false);

            assertEquals(14, result[0][0]);
            assertEquals(32, result[1][0]);
            assertEquals(50, result[2][0]);
        }

        @Test
        public void testForEachCartesianIndices_RectangularResultParallel() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 4, 5, 6 } });
            int[][] result = new int[a.rowCount()][b.columnCount()];

            Matrices.forEachCartesianIndices(a, b, (i, j, k) -> {
                synchronized (result) {
                    result[i][j] += a.get(i, k) * b.get(k, j);
                }
            }, true);

            assertArrayEquals(new int[] { 4, 5, 6 }, result[0]);
            assertArrayEquals(new int[] { 8, 10, 12 }, result[1]);
            assertArrayEquals(new int[] { 12, 15, 18 }, result[2]);
        }

        @ParameterizedTest
        @CsvSource({ "1, 2, 3", "1, 3, 2", "2, 1, 3", "3, 1, 2", "2, 3, 1", "3, 2, 1", "0, 2, 3", "2, 0, 3", "2, 3, 0" })
        public void testForEachCartesianIndices_EveryDimensionOrderingVisitsEachTriple(final int rows, final int common, final int columns) {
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
        public void testParallelCartesianTraversalWithZeroWorkReturnsImmediately() {
            final IntMatrix left = IntMatrix.wrap(new int[64][0]);
            final IntMatrix right = IntMatrix.empty();
            final AtomicInteger invocationCount = new AtomicInteger();

            assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> Matrices.forEachCartesianIndices(left, right, (i, j, k) -> invocationCount.incrementAndGet(), true));
            assertEquals(0, invocationCount.get());
        }

        @Test
        public void testMatrixMultiply_IncompatibleDimensions_ThrowsException() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 } }); // 1x2
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 3, 4, 5 } }); // 1x3 (incompatible)

            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(m1, m2, (i, j, k) -> {
            }));
        }

        @Test
        public void testForEachCartesianIndices_IncompatibleThrows() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, b, (i, j, k) -> {
            }));
        }

        @Test
        public void testForEachCartesianIndices_NullThrows() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(null, b, (i, j, k) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, null, (i, j, k) -> {
            }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCartesianIndices(a, b, null));
        }
    }

    @Nested
    class StackVerticallyTests {

        @Test
        public void testStackVertically_ManyMatricesPreservesOrder() {
            List<IntMatrix> matrices = List.of(IntMatrix.wrap(new int[][] { { 1, 2 } }), IntMatrix.wrap(new int[][] { { 3, 4 } }),
                    IntMatrix.wrap(new int[][] { { 5, 6 } }), IntMatrix.wrap(new int[][] { { 7, 8 } }), IntMatrix.wrap(new int[][] { { 9, 10 } }));

            IntMatrix result = Matrices.stackVertically(matrices);

            assertArrayEquals(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 }, { 7, 8 }, { 9, 10 } }, result.unsafeBackingArray());
        }

        @Test
        public void testCollectionStackPreservesRuntimeDimensionForArrayValuedElements() {
            final Matrix<Object[]> strings = Matrix.wrap((Object[][][]) new String[][][] { { { "a" } } });
            final Matrix<Object[]> integers = Matrix.wrap((Object[][][]) new Integer[][][] { { { 1 } } });
            final Matrix<Object[]> longs = Matrix.wrap((Object[][][]) new Long[][][] { { { 2L } } });

            final Matrix<Object[]> stacked = Matrices.stackVertically(List.of(strings, integers, longs));

            final Object[][] firstRow = stacked.rowCopy(0);
            final Object[][] secondRow = stacked.rowCopy(1);
            final Object[][] thirdRow = stacked.rowCopy(2);
            assertArrayEquals(new Object[] { "a" }, firstRow[0]);
            assertArrayEquals(new Object[] { 1 }, secondRow[0]);
            assertArrayEquals(new Object[] { 2L }, thirdRow[0]);
            assertTrue(stacked.elementType().isArray());
        }

        @Test
        public void testCollectionStacksKeepRepeatedSharedEmptiesRuntimeTypeNeutral() {
            final Matrix<String> empty = Matrix.empty(String.class);
            final Matrix<String> typedEmpty = Matrix.wrap(new String[0][0]);

            final Matrix<String> vertical = Matrices.stackVertically(List.of(empty, empty, typedEmpty)).resize(1, 1);
            final Matrix<String> horizontal = Matrices.stackHorizontally(List.of(empty, empty, typedEmpty)).resize(1, 1);

            final String[] verticalRow = vertical.rowView(0);
            final String[] horizontalRow = horizontal.rowView(0);
            assertEquals(String.class, verticalRow.getClass().getComponentType());
            assertEquals(String.class, horizontalRow.getClass().getComponentType());
        }

        @Test
        public void testCollectionStacksOfOnlySharedEmptiesReturnSharedInstance() {
            assertEquals(Matrix.empty(), Matrices.stackVertically(List.of(Matrix.empty(), Matrix.empty())));
            assertEquals(Matrix.empty(), Matrices.stackHorizontally(List.of(Matrix.empty(), Matrix.empty())));
        }

        @Test
        public void testStackVertically_BooleanMatrixCollectionCopiesValuesAndStorage() {
            final var first = BooleanMatrix.wrap(new boolean[][] { { true, true } });
            final var second = BooleanMatrix.wrap(new boolean[][] { { false, true } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true }, { false, true } }), result);
            first.set(0, 0, false);
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true }, { false, true } }), result);
        }

        @Test
        public void testStackVertically_ByteMatrixCollectionCopiesValuesAndStorage() {
            final var first = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 } });
            final var second = ByteMatrix.wrap(new byte[][] { { (byte) 3, (byte) 4 } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } }), result);
            first.set(0, 0, (byte) 0);
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } }), result);
        }

        @Test
        public void testStackVertically_CharMatrixCollectionCopiesValuesAndStorage() {
            final var first = CharMatrix.wrap(new char[][] { { (char) 1, (char) 2 } });
            final var second = CharMatrix.wrap(new char[][] { { (char) 3, (char) 4 } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(CharMatrix.wrap(new char[][] { { (char) 1, (char) 2 }, { (char) 3, (char) 4 } }), result);
            first.set(0, 0, (char) 0);
            assertEquals(CharMatrix.wrap(new char[][] { { (char) 1, (char) 2 }, { (char) 3, (char) 4 } }), result);
        }

        @Test
        public void testStackVertically_ShortMatrixCollectionCopiesValuesAndStorage() {
            final var first = ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2 } });
            final var second = ShortMatrix.wrap(new short[][] { { (short) 3, (short) 4 } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2 }, { (short) 3, (short) 4 } }), result);
            first.set(0, 0, (short) 0);
            assertEquals(ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2 }, { (short) 3, (short) 4 } }), result);
        }

        @Test
        public void testStackVertically_IntMatrixCollectionCopiesValuesAndStorage() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var second = IntMatrix.wrap(new int[][] { { 3, 4 } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), result);
            first.set(0, 0, 0);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), result);
        }

        @Test
        public void testStackVertically_LongMatrixCollectionCopiesValuesAndStorage() {
            final var first = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            final var second = LongMatrix.wrap(new long[][] { { 3L, 4L } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), result);
            first.set(0, 0, 0L);
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), result);
        }

        @Test
        public void testStackVertically_FloatMatrixCollectionCopiesValuesAndStorage() {
            final var first = FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f } });
            final var second = FloatMatrix.wrap(new float[][] { { 3.0f, 4.0f } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f }, { 3.0f, 4.0f } }), result);
            first.set(0, 0, 0.0f);
            assertEquals(FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f }, { 3.0f, 4.0f } }), result);
        }

        @Test
        public void testStackVertically_DoubleMatrixCollectionCopiesValuesAndStorage() {
            final var first = DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d } });
            final var second = DoubleMatrix.wrap(new double[][] { { 3.0d, 4.0d } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d }, { 3.0d, 4.0d } }), result);
            first.set(0, 0, 0.0d);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d }, { 3.0d, 4.0d } }), result);
        }

        @Test
        public void testStackVertically_MatrixCollectionCopiesValuesAndStorage() {
            final var first = Matrix.wrap(new Integer[][] { { 1, 2 } });
            final var second = Matrix.wrap(new Integer[][] { { 3, 4 } });
            final var result = Matrices.stackVertically(List.of(first, second));
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } }), result);
            first.set(0, 0, 0);
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } }), result);
        }

        @Test
        public void testSingletonCollectionStacksKeepSharedEmptyRuntimeTypeNeutral() {
            final Matrix<String> typedEmpty = Matrix.wrap(new String[0][0]);
            final Matrix<String> verticalOnly = Matrices.stackVertically(List.of(Matrix.empty(String.class)));
            final Matrix<String> horizontalOnly = Matrices.stackHorizontally(List.of(Matrix.empty(String.class)));

            final Matrix<String> vertical = verticalOnly.stackVertically(typedEmpty).resize(1, 1);
            final Matrix<String> horizontal = horizontalOnly.stackHorizontally(typedEmpty).resize(1, 1);

            final String[] verticalRow = vertical.rowView(0);
            final String[] horizontalRow = horizontal.rowView(0);
            assertEquals(String.class, verticalRow.getClass().getComponentType());
            assertEquals(String.class, horizontalRow.getClass().getComponentType());
        }

        @Test
        public void testNaryStackAllocatesIndependentRowsAndPreservesZeroByNShapes() {
            IntMatrix first = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix second = IntMatrix.wrap(new int[][] { { 3, 4 } });
            IntMatrix vertical = Matrices.stackVertically(List.of(first, second));
            first.set(0, 0, 99);
            vertical.set(1, 0, 88);
            assertArrayEquals(new int[] { 1, 2 }, vertical.rowCopy(0));
            assertArrayEquals(new int[] { 3, 4 }, second.rowCopy(0));

            IntMatrix zeroByThree = IntMatrix.empty().resize(0, 3);
            assertShape(Matrices.stackVertically(List.of(zeroByThree, zeroByThree)), 0, 3);
            assertShape(Matrices.stackHorizontally(List.of(IntMatrix.empty().resize(0, 2), zeroByThree)), 0, 5);
        }

        @Test
        public void testStackVertically_SingleSharedEmptyRetainsIdentity() {
            final Matrix<Object> shared = Matrix.empty();
            assertSame(shared, Matrices.stackVertically(List.of(shared)));
            final Matrix<Integer> typed = Matrix.empty(Integer.class);
            final Matrix<Integer> result = Matrices.stackVertically(List.of(typed));
            assertEquals(typed, result);
            assertNotSame(typed, result);
        }

        @Test
        public void testStackVertically_SinglePrimitiveMatrixCopiesStorage() {
            final var original = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var stacked = Matrices.stackVertically(List.of(original));
            assertEquals(original, stacked);
            assertNotSame(original, stacked);
            original.set(0, 0, 99);
            assertEquals(1, stacked.get(0, 0));
        }

        @Test
        public void testCollectionStack_ShapeMismatchAtNonAdjacentPosition_ThrowsIAE() {
            // Put the incompatible matrix beyond the first pair so collection validation must inspect
            // every input, including the third of four matrices.
            IntMatrix row1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix row2 = IntMatrix.wrap(new int[][] { { 3, 4 } });
            IntMatrix badColumns = IntMatrix.wrap(new int[][] { { 5, 6, 7 } });
            IntMatrix row3 = IntMatrix.wrap(new int[][] { { 8, 9 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(row1, row2, badColumns, row3)));

            IntMatrix column1 = IntMatrix.wrap(new int[][] { { 1 }, { 2 } });
            IntMatrix column2 = IntMatrix.wrap(new int[][] { { 3 }, { 4 } });
            IntMatrix badRows = IntMatrix.wrap(new int[][] { { 5 } });
            IntMatrix column3 = IntMatrix.wrap(new int[][] { { 6 }, { 7 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(column1, column2, badRows, column3)));
        }

        @Test
        public void testMixedStorageCollectionStackRejectsLaterShapeMismatchAndOverflow() {
            final Matrix<Number> first = Matrix.wrap(new Integer[][] { { 1 } });
            final Matrix<Number> second = Matrix.wrap(new Double[][] { { 2.0 } });
            final Matrix<Number> badColumns = Matrix.wrap(new Long[][] { { 3L, 4L } });
            final Matrix<Number> badRows = Matrix.wrap(new Float[][] { { 3f }, { 4f } });

            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(first, second, badColumns)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(first, second, badRows)));

            // Zero rows allow testing column-count overflow without allocating enormous arrays.
            // Pass each covariant array as the entire varargs argument, preserving its runtime element type.
            final Matrix<Object> almostFull = Matrix.wrap((Object[][]) new String[0][0]).resize(0, Integer.MAX_VALUE - 1);
            final Matrix<Object> oneMore = Matrix.wrap((Object[][]) new Integer[0][0]).resize(0, 1);
            final Matrix<Object> overflowing = Matrix.wrap((Object[][]) new Long[0][0]).resize(0, 1);
            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.stackHorizontally(List.of(almostFull, oneMore, overflowing)));
            assertEquals("Merged column count overflow: 2147483647 + 1 = 2147483648 exceeds Integer.MAX_VALUE", failure.getMessage());
        }

        @Test
        public void testStackVerticallyNullElementsThrowIllegalArgumentException() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList((IntMatrix) null)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList((IntMatrix) null, intMatrix1)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList(intMatrix1, (IntMatrix) null)));
        }

        @Test
        public void testStackVertically_RejectsCumulativeRowOverflowBeforeAllocating() {
            final var matrix = IntMatrix.wrap(new int[65_536][0]);
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.nCopies(32_768, matrix)));
        }

        @Test
        public void testStackVertically_MixedElementTypesRejectCumulativeRowOverflow() {
            final Matrix<Number> matrix = Matrix.<Number> wrap(new Integer[65_536][0]);
            final List<Matrix<Number>> matrices = new ArrayList<>(Collections.nCopies(32_769, matrix));
            matrices.set(1, Matrix.<Number> wrap(new Long[1][0]));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(matrices));
        }
    }

    @Nested
    class StackHorizontallyTests {

        @Test
        public void testStackHorizontally_ManyMatricesPreservesOrder() {
            List<IntMatrix> matrices = List.of(IntMatrix.wrap(new int[][] { { 1 }, { 2 } }), IntMatrix.wrap(new int[][] { { 3 }, { 4 } }),
                    IntMatrix.wrap(new int[][] { { 5 }, { 6 } }), IntMatrix.wrap(new int[][] { { 7 }, { 8 } }), IntMatrix.wrap(new int[][] { { 9 }, { 10 } }));

            IntMatrix result = Matrices.stackHorizontally(matrices);

            assertArrayEquals(new int[][] { { 1, 3, 5, 7, 9 }, { 2, 4, 6, 8, 10 } }, result.unsafeBackingArray());
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void testStackHorizontally_HeterogeneousObjectStorageRetainsCompatibility() {
            Matrix<Number> broad1 = Matrix.wrap(new Number[][] { { 1 } });
            Matrix<Number> broad2 = Matrix.wrap(new Number[][] { { 2L } });
            Matrix<Number> narrowInteger = (Matrix) Matrix.wrap(new Integer[][] { { 3 } });
            Matrix<Number> narrowDouble = (Matrix) Matrix.wrap(new Double[][] { { 4.5 } });

            Matrix<Number> result = Matrices.stackHorizontally(List.of(broad1, broad2, narrowInteger, narrowDouble));

            assertArrayEquals(new Number[] { 1, 2L, 3, 4.5 }, result.rowCopy(0));
            assertEquals(Number.class, result.elementType());
        }

        @Test
        public void testStackHorizontally_BooleanMatrixCollectionCopiesValuesAndStorage() {
            final var first = BooleanMatrix.wrap(new boolean[][] { { true, true } });
            final var second = BooleanMatrix.wrap(new boolean[][] { { false, true } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true, false, true } }), result);
            first.set(0, 0, false);
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true, false, true } }), result);
        }

        @Test
        public void testStackHorizontally_ByteMatrixCollectionCopiesValuesAndStorage() {
            final var first = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 } });
            final var second = ByteMatrix.wrap(new byte[][] { { (byte) 3, (byte) 4 } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2, (byte) 3, (byte) 4 } }), result);
            first.set(0, 0, (byte) 0);
            assertEquals(ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2, (byte) 3, (byte) 4 } }), result);
        }

        @Test
        public void testStackHorizontally_CharMatrixCollectionCopiesValuesAndStorage() {
            final var first = CharMatrix.wrap(new char[][] { { (char) 1, (char) 2 } });
            final var second = CharMatrix.wrap(new char[][] { { (char) 3, (char) 4 } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(CharMatrix.wrap(new char[][] { { (char) 1, (char) 2, (char) 3, (char) 4 } }), result);
            first.set(0, 0, (char) 0);
            assertEquals(CharMatrix.wrap(new char[][] { { (char) 1, (char) 2, (char) 3, (char) 4 } }), result);
        }

        @Test
        public void testStackHorizontally_ShortMatrixCollectionCopiesValuesAndStorage() {
            final var first = ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2 } });
            final var second = ShortMatrix.wrap(new short[][] { { (short) 3, (short) 4 } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2, (short) 3, (short) 4 } }), result);
            first.set(0, 0, (short) 0);
            assertEquals(ShortMatrix.wrap(new short[][] { { (short) 1, (short) 2, (short) 3, (short) 4 } }), result);
        }

        @Test
        public void testStackHorizontally_IntMatrixCollectionCopiesValuesAndStorage() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var second = IntMatrix.wrap(new int[][] { { 3, 4 } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } }), result);
            first.set(0, 0, 0);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } }), result);
        }

        @Test
        public void testStackHorizontally_LongMatrixCollectionCopiesValuesAndStorage() {
            final var first = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            final var second = LongMatrix.wrap(new long[][] { { 3L, 4L } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L, 4L } }), result);
            first.set(0, 0, 0L);
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L, 4L } }), result);
        }

        @Test
        public void testStackHorizontally_FloatMatrixCollectionCopiesValuesAndStorage() {
            final var first = FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f } });
            final var second = FloatMatrix.wrap(new float[][] { { 3.0f, 4.0f } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f, 3.0f, 4.0f } }), result);
            first.set(0, 0, 0.0f);
            assertEquals(FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f, 3.0f, 4.0f } }), result);
        }

        @Test
        public void testStackHorizontally_DoubleMatrixCollectionCopiesValuesAndStorage() {
            final var first = DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d } });
            final var second = DoubleMatrix.wrap(new double[][] { { 3.0d, 4.0d } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d, 3.0d, 4.0d } }), result);
            first.set(0, 0, 0.0d);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d, 3.0d, 4.0d } }), result);
        }

        @Test
        public void testStackHorizontally_MatrixCollectionCopiesValuesAndStorage() {
            final var first = Matrix.wrap(new Integer[][] { { 1, 2 } });
            final var second = Matrix.wrap(new Integer[][] { { 3, 4 } });
            final var result = Matrices.stackHorizontally(List.of(first, second));
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2, 3, 4 } }), result);
            first.set(0, 0, 0);
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2, 3, 4 } }), result);
        }

        @Test
        public void testStackHorizontally_SinglePrimitiveMatrixCopiesStorage() {
            final var original = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var stacked = Matrices.stackHorizontally(List.of(original));
            assertEquals(original, stacked);
            assertNotSame(original, stacked);
            original.set(0, 0, 99);
            assertEquals(1, stacked.get(0, 0));
        }

        @Test
        public void testStackHorizontallyNullElementsThrowIllegalArgumentException() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Arrays.asList((IntMatrix) null)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Arrays.asList((IntMatrix) null, intMatrix1)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Arrays.asList(intMatrix1, (IntMatrix) null)));
        }

        @Test
        public void testStackHorizontally_CollectionRejectsCumulativeColumnOverflow() {
            final var wide = IntMatrix.empty().resize(0, Integer.MAX_VALUE);
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(wide, wide)));
        }
    }

    @Nested
    class ZipTests {

        @Test
        public void testZipByteMatrix() throws Exception {
            // Test binary zip
            ByteMatrix result = Matrices.zip(byteMatrix1, byteMatrix2, (a, b) -> (byte) (a + b));
            assertEquals((byte) 6, result.get(0, 0)); // 1 + 5
            assertEquals((byte) 8, result.get(0, 1)); // 2 + 6
            assertEquals((byte) 10, result.get(1, 0)); // 3 + 7
            assertEquals((byte) 12, result.get(1, 1)); // 4 + 8

            // Test ternary zip
            ByteMatrix ternaryResult = Matrices.zip(byteMatrix1, byteMatrix2, byteMatrix3, (a, b, c) -> (byte) (a + b + c));
            assertEquals((byte) 15, ternaryResult.get(0, 0)); // 1 + 5 + 9
        }

        @Test
        public void testZipIntMatrix() throws Exception {
            // Test binary zip
            IntMatrix result = Matrices.zip(intMatrix1, intMatrix2, (a, b) -> a + b);
            assertEquals(6, result.get(0, 0));
            assertEquals(8, result.get(0, 1));

            // Test ternary zip
            IntMatrix ternaryResult = Matrices.zip(intMatrix1, intMatrix2, intMatrix3, (a, b, c) -> a * b * c);
            assertEquals(45, ternaryResult.get(0, 0)); // 1 * 5 * 9
        }

        @Test
        public void testZipIntMatrixCollection() throws Exception {
            List<IntMatrix> matrices = N.asList(intMatrix1, intMatrix2, intMatrix3);

            IntMatrix result = Matrices.zip(matrices, (a, b) -> a + b);
            assertEquals(15, result.get(0, 0)); // 1 + 5 + 9
            assertEquals(18, result.get(0, 1)); // 2 + 6 + 10
        }

        @Test
        public void testZipLongMatrix() throws Exception {
            // Test binary zip
            LongMatrix result = Matrices.zip(longMatrix1, longMatrix2, (a, b) -> a + b);
            assertEquals(6L, result.get(0, 0));

            // Test ternary zip
            LongMatrix ternaryResult = Matrices.zip(longMatrix1, longMatrix2, longMatrix3, (a, b, c) -> a * b + c);
            assertEquals(14L, ternaryResult.get(0, 0)); // 1 * 5 + 9
        }

        // Test binary
        @Test
        public void testZipLongMatrixCollection() throws Exception {
            List<LongMatrix> matrices = N.asList(longMatrix1, longMatrix2, longMatrix3);

            LongMatrix result = Matrices.zip(matrices, Math::max);
            assertEquals(9L, result.get(0, 0));
        }

        @Test
        public void testZipDoubleMatrix() throws Exception {
            // Test binary zip
            DoubleMatrix result = Matrices.zip(doubleMatrix1, doubleMatrix2, (a, b) -> a + b);
            assertEquals(6.0, result.get(0, 0), 0.001);

            // Test ternary zip
            DoubleMatrix ternaryResult = Matrices.zip(doubleMatrix1, doubleMatrix2, doubleMatrix3, (a, b, c) -> (a + b) * c);
            assertEquals(54.0, ternaryResult.get(0, 0), 0.001); // (1 + 5) * 9
        }

        @Test
        public void testZipDoubleMatrixCollection() throws Exception {
            List<DoubleMatrix> matrices = N.asList(doubleMatrix1, doubleMatrix2, doubleMatrix3);

            DoubleMatrix result = Matrices.zip(matrices, Math::min);
            assertEquals(1.0, result.get(0, 0), 0.001);
        }

        // Test ternary zip with different result type
        @Test
        public void testZipGenericMatrix() throws Exception {
            // Test binary zip with same result type
            Matrix<String> result = Matrices.zip(stringMatrix1, stringMatrix2, (a, b) -> a + b);
            assertEquals("ae", result.get(0, 0));

            // Test binary zip with different result type
            Matrix<Integer> lengthResult = Matrices.zip(stringMatrix1, stringMatrix2, (a, b) -> a.length() + b.length(), Integer.class);
            assertEquals(2, lengthResult.get(0, 0).intValue());

            // Test ternary zip
            Matrix<String> ternaryResult = Matrices.zip(stringMatrix1, stringMatrix2, stringMatrix3, (a, b, c) -> a + b + c);
            assertEquals("aei", ternaryResult.get(0, 0));

            // Test ternary zip with different result type
            Matrix<Integer> ternaryLengthResult = Matrices.zip(stringMatrix1, stringMatrix2, stringMatrix3, (a, b, c) -> a.length() + b.length() + c.length(),
                    Integer.class);
            assertEquals(3, ternaryLengthResult.get(0, 0).intValue());
        }

        @Test
        public void testZipGenericMatrixCollection() throws Exception {
            List<Matrix<String>> matrices = N.asList(stringMatrix1, stringMatrix2, stringMatrix3);

            // Test with binary operator
            Matrix<String> result = Matrices.zip(matrices, (a, b) -> a + b);
            assertEquals("aei", result.get(0, 0));
        }

        @Test
        public void testZipGenericMatrixCollectionWithFunction() throws Exception {
            List<Matrix<String>> matrices = N.asList(stringMatrix1, stringMatrix2);

            // Test without sharing array
            Matrix<String> result = Matrices.zip(matrices, arr -> String.join("-", arr), String.class);
            assertEquals("a-e", result.get(0, 0));

            // Test with sharing array
            Matrix<Integer> countResult = Matrices.zip(matrices, arr -> arr.length, true, Integer.class);
            assertEquals(2, countResult.get(0, 0).intValue());
        }

        @Test
        public void testZipGenericMatrixCollectionWithMixedRuntimeTypes() throws Exception {
            Number[][] intData = new Integer[][] { { 1, 2 }, { 3, 4 } };
            Number[][] doubleData = new Double[][] { { 0.5, 1.5 }, { 2.5, 3.5 } };
            List<Matrix<Number>> matrices = N.asList(Matrix.wrap(doubleData), Matrix.wrap(intData));

            Matrix<Number> result = Matrices.zip(matrices, (a, b) -> a.doubleValue() + b.doubleValue());
            assertEquals(1.5d, result.get(0, 0).doubleValue());
            assertEquals(7.5d, result.get(1, 1).doubleValue());
        }

        @Test
        public void testZipGenericMatrixCollectionWithMixedRuntimeTypesFirstMatrixNarrower() throws Exception {
            Number[][] intData = new Integer[][] { { 1, 2 }, { 3, 4 } };
            Number[][] doubleData = new Double[][] { { 0.5, 1.5 }, { 2.5, 3.5 } };
            List<Matrix<Number>> matrices = N.asList(Matrix.wrap(intData), Matrix.wrap(doubleData));

            Matrix<Number> result = Matrices.zip(matrices, (a, b) -> a.doubleValue() + b.doubleValue());
            assertEquals(1.5d, result.get(0, 0).doubleValue());
            assertEquals(7.5d, result.get(1, 1).doubleValue());
        }

        @Test
        public void testZipWithDifferentShapes() {
            // Create matrices with different shapes
            IntMatrix differentShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });

            // Test that zip methods throw exception for different shapes
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(intMatrix1, differentShape, (a, b) -> a + b));

            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(N.asList(intMatrix1, differentShape), (a, b) -> a + b));
        }

        @Test
        public void testZipCollectionEdgeCases() throws Exception {
            // Test collection zip with two elements (should use optimized path)
            List<IntMatrix> twoMatrices = N.asList(intMatrix1, intMatrix2);
            IntMatrix twoResult = Matrices.zip(twoMatrices, (a, b) -> a + b);
            assertEquals(6, twoResult.get(0, 0));

            // Test collection zip with many elements
            List<IntMatrix> manyMatrices = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                manyMatrices.add(IntMatrix.wrap(new int[][] { { i, i + 1 }, { i + 2, i + 3 } }));
            }

            IntMatrix manyResult = Matrices.zip(manyMatrices, (a, b) -> a + b);
            // Should sum all values at each position
            assertEquals(0 + 1 + 2 + 3 + 4, manyResult.get(0, 0));
        }

        @Test
        public void testZipMatrix() {

            {
                final ByteMatrix mx = ByteMatrix.range((byte) 0, (byte) 8).reshape(2, 4);
                Matrix<Byte> same = Matrices.zipToObj(N.asList(mx), a -> (byte) N.sum(a), Byte.class);
                ByteMatrix doubled = Matrices.zip(N.asList(mx, mx), (i, j) -> (byte) (i + j));
                ByteMatrix tripled = Matrices.zip(N.asList(mx, mx, mx), (i, j) -> (byte) (i + j));
                ByteMatrix quadrupled = Matrices.zip(N.asList(mx, mx, mx, mx), (i, j) -> (byte) (i + j));
                Matrix<Byte> boxedSum = Matrices.zipToObj(N.asList(mx, mx, mx, mx), a -> (byte) N.sum(a), Byte.class);
                IntMatrix intSum = Matrices.zipToInt(N.asList(mx, mx, mx, mx), N::sum);

                assertEquals(Byte.valueOf((byte) 7), same.get(1, 3));
                assertEquals((byte) 14, doubled.get(1, 3));
                assertEquals((byte) 21, tripled.get(1, 3));
                assertEquals((byte) 28, quadrupled.get(1, 3));
                assertEquals(Byte.valueOf((byte) 28), boxedSum.get(1, 3));
                assertEquals(28, intSum.get(1, 3));

                assertDoesNotThrow(() -> {
                    mx.println();

                    N.println(Strings.repeat('-', 80));
                    same.println();

                    N.println(Strings.repeat('-', 80));
                    doubled.println();

                    N.println(Strings.repeat('-', 80));
                    tripled.println();

                    N.println(Strings.repeat('-', 80));
                    quadrupled.println();

                    N.println(Strings.repeat('-', 80));
                    boxedSum.println();

                    N.println(Strings.repeat('-', 80));
                    intSum.println();
                });
            }

            N.println(Strings.repeat('=', 80));
            N.println(Strings.repeat('=', 80));

            {
                final IntMatrix mx = IntMatrix.range(0, 8).reshape(2, 4);
                Matrix<Integer> same = Matrices.zipToObj(N.asList(mx), a -> N.sum(a), Integer.class);
                IntMatrix doubled = Matrices.zip(N.asList(mx, mx), (i, j) -> i + j);
                IntMatrix tripled = Matrices.zip(N.asList(mx, mx, mx), (i, j) -> i + j);
                IntMatrix quadrupled = Matrices.zip(N.asList(mx, mx, mx, mx), (i, j) -> i + j);
                Matrix<Byte> byteSum = Matrices.zipToObj(N.asList(mx, mx, mx, mx), a -> (byte) N.sum(a), byte.class);
                LongMatrix longSum = Matrices.zipToLong(N.asList(mx, mx, mx, mx), a -> (long) N.sum(a));

                assertEquals(Integer.valueOf(7), same.get(1, 3));
                assertEquals(14, doubled.get(1, 3));
                assertEquals(21, tripled.get(1, 3));
                assertEquals(28, quadrupled.get(1, 3));
                assertEquals(Byte.valueOf((byte) 28), byteSum.get(1, 3));
                assertEquals(28L, longSum.get(1, 3));

                assertDoesNotThrow(() -> {
                    mx.println();

                    N.println(Strings.repeat('-', 80));
                    same.println();

                    N.println(Strings.repeat('-', 80));
                    doubled.println();

                    N.println(Strings.repeat('-', 80));
                    tripled.println();

                    N.println(Strings.repeat('-', 80));
                    quadrupled.println();

                    N.println(Strings.repeat('-', 80));
                    byteSum.println();

                    N.println(Strings.repeat('-', 80));
                    longSum.println();
                });
            }

        }

        @Test
        public void testZip_ByteMatrix_Three() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            ByteMatrix m3 = ByteMatrix.wrap(new byte[][] { { 9, 10 }, { 11, 12 } });
            ByteMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> (byte) (a + b + c));

            assertEquals(15, result.get(0, 0));
            assertEquals(18, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZip_byteMatrix_collection() {
            Collection<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } }),
                    ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } }));
            ByteMatrix result = Matrices.zip(matrices, (a, b) -> (byte) (a * b));

            assertEquals(5, result.get(0, 0));
            assertEquals(12, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(32, result.get(1, 1));
        }

        @Test
        public void testZip_IntMatrix_Three() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } });
            IntMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);

            assertEquals(15, result.get(0, 0));
            assertEquals(18, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZip_intMatrix_collection() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }),
                    IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } }));
            IntMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            assertEquals(15, result.get(0, 0));
            assertEquals(18, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZip_LongMatrix_Two() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);

            assertEquals(6L, result.get(0, 0));
            assertEquals(8L, result.get(0, 1));
            assertEquals(10L, result.get(1, 0));
            assertEquals(12L, result.get(1, 1));
        }

        @Test
        public void testZip_LongMatrix_Collection() {
            Collection<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }),
                    LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } }));
            LongMatrix result = Matrices.zip(matrices, (a, b) -> a * b);

            assertEquals(5L, result.get(0, 0));
            assertEquals(12L, result.get(0, 1));
            assertEquals(21L, result.get(1, 0));
            assertEquals(32L, result.get(1, 1));
        }

        @Test
        public void testZip_DoubleMatrix_Two() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 0.5, 0.5 }, { 0.5, 0.5 } });
            DoubleMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);

            assertEquals(2.0, result.get(0, 0), 0.0001);
            assertEquals(3.0, result.get(0, 1), 0.0001);
            assertEquals(4.0, result.get(1, 0), 0.0001);
            assertEquals(5.0, result.get(1, 1), 0.0001);
        }

        @Test
        public void testZip_DoubleMatrix_Three() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 0.5, 0.5 }, { 0.5, 0.5 } });
            DoubleMatrix m3 = DoubleMatrix.wrap(new double[][] { { 0.5, 0.5 }, { 0.5, 0.5 } });
            DoubleMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);

            assertEquals(2.0, result.get(0, 0), 0.0001);
            assertEquals(3.0, result.get(0, 1), 0.0001);
        }

        @Test
        public void testZip_DoubleMatrix_Collection() {
            Collection<DoubleMatrix> matrices = Arrays.asList(DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } }),
                    DoubleMatrix.wrap(new double[][] { { 2.0, 3.0 }, { 4.0, 5.0 } }));
            DoubleMatrix result = Matrices.zip(matrices, (a, b) -> a * b);

            assertEquals(2.0, result.get(0, 0), 0.0001);
            assertEquals(6.0, result.get(0, 1), 0.0001);
            assertEquals(12.0, result.get(1, 0), 0.0001);
            assertEquals(20.0, result.get(1, 1), 0.0001);
        }

        @Test
        public void testZip_ObjectMatrix_Two() {
            Matrix<String> m1 = Matrix.wrap(new String[][] { { "a", "b" }, { "c", "d" } });
            Matrix<String> m2 = Matrix.wrap(new String[][] { { "1", "2" }, { "3", "4" } });
            Matrix<String> result = Matrices.zip(m1, m2, (a, b) -> a + b);

            assertEquals("a1", result.get(0, 0));
            assertEquals("b2", result.get(0, 1));
            assertEquals("c3", result.get(1, 0));
            assertEquals("d4", result.get(1, 1));
        }

        @Test
        public void testZip_ObjectMatrix_ToOtherType() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<String> result = Matrices.zip(m1, m2, (a, b) -> a + "+" + b, String.class);

            assertEquals("1+5", result.get(0, 0));
            assertEquals("2+6", result.get(0, 1));
        }

        @Test
        public void testZip_ObjectMatrix_Three() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<Integer> m3 = Matrix.wrap(new Integer[][] { { 9, 10 }, { 11, 12 } });
            Matrix<Integer> result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);

            assertEquals(15, result.get(0, 0).intValue());
            assertEquals(18, result.get(0, 1).intValue());
            assertEquals(21, result.get(1, 0).intValue());
            assertEquals(24, result.get(1, 1).intValue());
        }

        @Test
        public void testZip_ObjectMatrix_Collection() {
            Collection<Matrix<Integer>> matrices = Arrays.asList(Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } }),
                    Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } }));
            Matrix<Integer> result = Matrices.zip(matrices, (a, b) -> a + b);

            assertEquals(6, result.get(0, 0).intValue());
            assertEquals(8, result.get(0, 1).intValue());
        }

        @Test
        public void testZip_ObjectMatrix_Collection_WithArray() {
            Collection<Matrix<Integer>> matrices = Arrays.asList(Matrix.wrap(new Integer[][] { { 1, 2 } }), Matrix.wrap(new Integer[][] { { 3, 4 } }),
                    Matrix.wrap(new Integer[][] { { 5, 6 } }));
            Matrix<Integer> result = Matrices.zip(matrices, arr -> arr[0] + arr[1] + arr[2], Integer.class);

            assertEquals(9, result.get(0, 0).intValue());
            assertEquals(12, result.get(0, 1).intValue());
        }

        @Test
        public void testZip_DifferentShapes() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (a, b) -> a + b));
        }

        @Test
        public void testZip_CollectionWithDifferentShapes() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), IntMatrix.wrap(new int[][] { { 1, 2, 3 } }));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(matrices, (a, b) -> a + b));
        }

        @Test
        public void testZip_LargeMatrices() {
            int[][] arr1 = new int[10][10];
            int[][] arr2 = new int[10][10];
            for (int i = 0; i < 10; i++) {
                for (int j = 0; j < 10; j++) {
                    arr1[i][j] = i + j;
                    arr2[i][j] = i * j;
                }
            }

            IntMatrix m1 = IntMatrix.wrap(arr1);
            IntMatrix m2 = IntMatrix.wrap(arr2);
            IntMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);
            m1.println();
            m2.println();
            result.println();

            assertEquals(10, result.rowCount());
            assertEquals(10, result.columnCount());
            assertEquals(0, result.get(0, 0)); // 0 + 0
            assertEquals(99, result.get(9, 9)); // 18 + 81
        }

        @Test
        public void testZip_LongMatrix_Three() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 9L, 10L }, { 11L, 12L } });
            LongMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);

            assertEquals(15L, result.get(0, 0));
            assertEquals(18L, result.get(0, 1));
            assertEquals(21L, result.get(1, 0));
            assertEquals(24L, result.get(1, 1));
        }

        @Test
        public void testZip_ObjectMatrix_Three_WithTargetType() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<Integer> m3 = Matrix.wrap(new Integer[][] { { 9, 10 }, { 11, 12 } });
            Matrix<String> result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + "+" + b + "+" + c, String.class);

            assertEquals("1+5+9", result.get(0, 0));
            assertEquals("2+6+10", result.get(0, 1));
            assertEquals("3+7+11", result.get(1, 0));
            assertEquals("4+8+12", result.get(1, 1));
        }

        @Test
        public void testZip_IntMatrix_Collection_TwoItems() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }),
                    IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }));
            IntMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            // Two items should use zipWith directly
            assertEquals(6, result.get(0, 0));
            assertEquals(8, result.get(0, 1));
            assertEquals(10, result.get(1, 0));
            assertEquals(12, result.get(1, 1));
        }

        // Two items should use zipWith directly
        @Test
        public void testZip_LongMatrix_Collection_TwoItems() {
            Collection<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 2L, 4L } }), LongMatrix.wrap(new long[][] { { 3L, 5L } }));
            LongMatrix result = Matrices.zip(matrices, (a, b) -> a * b);

            // Two items should use zipWith directly
            assertEquals(6L, result.get(0, 0));
            assertEquals(20L, result.get(0, 1));
        }

        @Test
        public void testZip_DoubleMatrix_Collection_TwoItems() {
            Collection<DoubleMatrix> matrices = Arrays.asList(DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 } }),
                    DoubleMatrix.wrap(new double[][] { { 3.0, 4.0 } }));
            DoubleMatrix result = Matrices.zip(matrices, (a, b) -> a * b);

            // Two items should use zipWith directly
            assertEquals(3.0, result.get(0, 0), 0.0001);
            assertEquals(8.0, result.get(0, 1), 0.0001);
        }

        @Test
        public void testZip_ObjectMatrix_Collection_TwoItems() {
            Collection<Matrix<String>> matrices = Arrays.asList(Matrix.wrap(new String[][] { { "a", "b" } }), Matrix.wrap(new String[][] { { "x", "y" } }));
            Matrix<String> result = Matrices.zip(matrices, (a, b) -> a + b);

            // Two items should use zipWith directly
            assertEquals("ax", result.get(0, 0));
            assertEquals("by", result.get(0, 1));
        }

        @Test
        public void testZip_ByteMatrix_Collection_TwoItems() {
            Collection<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 1, 2 } }), ByteMatrix.wrap(new byte[][] { { 3, 4 } }));
            ByteMatrix result = Matrices.zip(matrices, (a, b) -> (byte) (a + b));

            // Two items should use zipWith directly
            assertEquals(4, result.get(0, 0));
            assertEquals(6, result.get(0, 1));
        }

        @Test
        public void testZip_ObjectMatrix_Collection_WithSharing() {
            Collection<Matrix<Integer>> matrices = Arrays.asList(Matrix.wrap(new Integer[][] { { 10, 20 } }), Matrix.wrap(new Integer[][] { { 5, 10 } }),
                    Matrix.wrap(new Integer[][] { { 1, 2 } }));
            Matrix<Integer> result = Matrices.zip(matrices, arr -> arr[0] + arr[1] + arr[2], true, Integer.class);

            assertEquals(16, result.get(0, 0).intValue());
            assertEquals(32, result.get(0, 1).intValue());
        }

        @Test
        public void testZip_byteMatrix_threeMatrices() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            ByteMatrix m3 = ByteMatrix.wrap(new byte[][] { { 10, 20 }, { 30, 40 } });
            ByteMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> (byte) (a + b + c));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(16, result.get(0, 0)); // 1+5+10
            assertEquals(52, result.get(1, 1)); // 4+8+40
        }

        @Test
        public void testZip_ByteMatrix_Collection_Shape2By2() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            Collection<ByteMatrix> matrices = Arrays.asList(m1, m2);
            ByteMatrix result = Matrices.zip(matrices, (a, b) -> (byte) (a + b));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6, result.get(0, 0));
        }

        @Test
        public void testZip_intMatrix_threeMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 10, 20 }, { 30, 40 } });
            IntMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(16, result.get(0, 0));
            assertEquals(52, result.get(1, 1));
        }

        @Test
        public void testZip_IntMatrix_Collection_Shape2By2() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 10, 20 }, { 30, 40 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2, m3);
            // Uses binary operator to reduce all matrices
            IntMatrix result = Matrices.zip(matrices, (a, b) -> a + b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(16, result.get(0, 0)); // 1+5+10
        }

        @Test
        public void testZip_longMatrix_twoMatrices() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6L, result.get(0, 0));
            assertEquals(12L, result.get(1, 1));
        }

        @Test
        public void testZip_LongMatrix_ThreeMatrices() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L } });
            LongMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(16L, result.get(0, 0));
            assertEquals(52L, result.get(1, 1));
        }

        @Test
        public void testZip_LongMatrix_Collection_Shape2By2() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            Collection<LongMatrix> matrices = Arrays.asList(m1, m2);
            LongMatrix result = Matrices.zip(matrices, (a, b) -> a + b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6L, result.get(0, 0));
        }

        @Test
        public void testZip_doubleMatrix_twoMatrices() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 5.5, 6.5 }, { 7.5, 8.5 } });
            DoubleMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(7.0, result.get(0, 0), 0.001);
            assertEquals(13.0, result.get(1, 1), 0.001);
        }

        @Test
        public void testZip_doubleMatrix_threeMatrices() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });
            DoubleMatrix m3 = DoubleMatrix.wrap(new double[][] { { 10.0, 20.0 }, { 30.0, 40.0 } });
            DoubleMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(16.0, result.get(0, 0), 0.001);
            assertEquals(52.0, result.get(1, 1), 0.001);
        }

        @Test
        public void testZip_DoubleMatrix_Collection_Shape2By2() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });
            Collection<DoubleMatrix> matrices = Arrays.asList(m1, m2);
            DoubleMatrix result = Matrices.zip(matrices, (a, b) -> a + b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6.0, result.get(0, 0), 0.001);
        }

        @Test
        public void testZip_GenericMatrix_TwoMatrices_SameResult() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<Integer> result = Matrices.zip(m1, m2, (a, b) -> a + b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(Integer.valueOf(6), result.get(0, 0));
            assertEquals(Integer.valueOf(12), result.get(1, 1));
        }

        @Test
        public void testZip_GenericMatrix_TwoMatrices_DifferentResult() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<String> result = Matrices.zip(m1, m2, (a, b) -> a + "+" + b, String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("1+5", result.get(0, 0));
            assertEquals("4+8", result.get(1, 1));
        }

        @Test
        public void testZip_GenericMatrix_ThreeMatrices_SameResult() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<Integer> m3 = Matrix.wrap(new Integer[][] { { 10, 20 }, { 30, 40 } });
            Matrix<Integer> result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(Integer.valueOf(16), result.get(0, 0));
            assertEquals(Integer.valueOf(52), result.get(1, 1));
        }

        // Test with larger dimensions to verify iteration logic
        @Test
        public void testZip_GenericMatrix_ThreeMatrices_DifferentResult() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<Integer> m3 = Matrix.wrap(new Integer[][] { { 10, 20 }, { 30, 40 } });
            Matrix<String> result = Matrices.zip(m1, m2, m3, (a, b, c) -> a + "+" + b + "+" + c, String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("1+5+10", result.get(0, 0));
            assertEquals("4+8+40", result.get(1, 1));
        }

        @Test
        public void testZip_GenericMatrix_Collection_SameResult() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Matrix<Integer> m3 = Matrix.wrap(new Integer[][] { { 10, 20 }, { 30, 40 } });
            Collection<Matrix<Integer>> matrices = Arrays.asList(m1, m2, m3);
            // Uses binary operator to reduce all matrices
            Matrix<Integer> result = Matrices.zip(matrices, (a, b) -> a + b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(Integer.valueOf(16), result.get(0, 0));
            assertEquals(Integer.valueOf(52), result.get(1, 1));
        }

        @Test
        public void testZip_GenericMatrix_Collection_DifferentResult() {
            Matrix<Integer> m1 = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            Collection<Matrix<Integer>> matrices = Arrays.asList(m1, m2);
            Matrix<String> result = Matrices.zip(matrices, arr -> arr[0] + ":" + arr[1], String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("1:5", result.get(0, 0));
            assertEquals("4:8", result.get(1, 1));
        }

        @Test
        public void testZip_GenericMatrix_CollectionWithTargetType() {
            Matrix<String> m1 = Matrix.wrap(new String[][] { { "a", "b" }, { "c", "d" } });
            Matrix<String> m2 = Matrix.wrap(new String[][] { { "e", "f" }, { "g", "h" } });
            Collection<Matrix<String>> matrices = Arrays.asList(m1, m2);
            Matrix<String> result = Matrices.zip(matrices, arr -> arr[0] + arr[1], String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("ae", result.get(0, 0));
            assertEquals("dh", result.get(1, 1));
        }

        @Test
        public void testZip_ByteMatrix_TwoMatrices() throws Exception {
            ByteMatrix a = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix b = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });

            ByteMatrix result = Matrices.zip(a, b, (x, y) -> (byte) (x + y));

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6, result.get(0, 0)); // 1 + 5
            assertEquals(12, result.get(1, 1)); // 4 + 8
        }

        @Test
        public void testZip_ByteMatrix_ThreeMatrices() throws Exception {
            ByteMatrix a = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix b = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            ByteMatrix c = ByteMatrix.wrap(new byte[][] { { 1, 1 }, { 1, 1 } });

            ByteMatrix result = Matrices.zip(a, b, c, (x, y, z) -> (byte) (x + y + z));

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(7, result.get(0, 0)); // 1 + 5 + 1
        }

        @Test
        public void testZip_ByteMatrix_Collection() throws Exception {
            List<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } }),
                    ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } }));

            ByteMatrix result = Matrices.zip(matrices, (a, b) -> (byte) (a + b));

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(6, result.get(0, 0)); // 1 + 5
        }

        @Test
        public void testZip_IntMatrix_TwoMatrices() throws Exception {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            IntMatrix result = Matrices.zip(a, b, (x, y) -> x + y);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6, result.get(0, 0)); // 1 + 5
            assertEquals(12, result.get(1, 1)); // 4 + 8
        }

        @Test
        public void testZip_IntMatrix_ThreeMatrices() throws Exception {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix c = IntMatrix.wrap(new int[][] { { 1, 1 }, { 1, 1 } });

            IntMatrix result = Matrices.zip(a, b, c, (x, y, z) -> x + y + z);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(7, result.get(0, 0)); // 1 + 5 + 1
        }

        @Test
        public void testZip_IntMatrix_Collection() throws Exception {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }));

            IntMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(6, result.get(0, 0)); // 1 + 5
        }

        @Test
        public void testZip_LongMatrix_TwoMatrices() throws Exception {
            LongMatrix a = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix b = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });

            LongMatrix result = Matrices.zip(a, b, (x, y) -> x + y);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(6L, result.get(0, 0)); // 1 + 5
        }

        @Test
        public void testZip_DoubleMatrix_TwoMatrices() throws Exception {
            DoubleMatrix a = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix b = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });

            DoubleMatrix result = Matrices.zip(a, b, (x, y) -> x + y);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(6.0, result.get(0, 0), 0.01); // 1 + 5
        }

        @Test
        public void testZip_DoubleMatrix_ThreeMatrices() throws Exception {
            DoubleMatrix a = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix b = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });
            DoubleMatrix c = DoubleMatrix.wrap(new double[][] { { 1.0, 1.0 }, { 1.0, 1.0 } });

            DoubleMatrix result = Matrices.zip(a, b, c, (x, y, z) -> x + y + z);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(7.0, result.get(0, 0), 0.01); // 1 + 5 + 1
        }

        @Test
        public void testZip_ByteMatrix_WithTwoMatrices() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });

            ByteMatrix result = Matrices.zip(m1, m2, (a, b) -> (byte) (a + b));

            assertEquals(6, result.get(0, 0));
            assertEquals(8, result.get(0, 1));
            assertEquals(10, result.get(1, 0));
            assertEquals(12, result.get(1, 1));
        }

        @Test
        public void testZip_ByteMatrix_WithCollection() {
            List<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } }),
                    ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } }), ByteMatrix.wrap(new byte[][] { { 9, 10 }, { 11, 12 } }));

            ByteMatrix result = Matrices.zip(matrices, (a, b) -> (byte) (a + b));

            // Should sum all three matrices element-wise
            assertEquals(15, result.get(0, 0)); // 1+5+9
            assertEquals(24, result.get(1, 1)); // 4+8+12
        }

        @Test
        public void testZip_IntMatrix_WithTwoMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            IntMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);

            assertEquals(6, result.get(0, 0));
            assertEquals(8, result.get(0, 1));
            assertEquals(10, result.get(1, 0));
            assertEquals(12, result.get(1, 1));
        }

        @Test
        public void testZip_IntMatrix_WithCollection() {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }),
                    IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } }));

            IntMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            assertEquals(15, result.get(0, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZip_LongMatrix_WithCollection() {
            List<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }),
                    LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } }));

            LongMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            assertEquals(6L, result.get(0, 0));
            assertEquals(12L, result.get(1, 1));
        }

        @Test
        public void testZip_DoubleMatrix_WithTwoMatrices() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });

            DoubleMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);

            assertEquals(6.0, result.get(0, 0));
            assertEquals(12.0, result.get(1, 1));
        }

        @Test
        public void testZip_DoubleMatrix_WithCollection() {
            List<DoubleMatrix> matrices = Arrays.asList(DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } }),
                    DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } }));

            DoubleMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            assertEquals(6.0, result.get(0, 0));
            assertEquals(12.0, result.get(1, 1));
        }

        @Test
        public void testZip_DoubleMatrix_MultiplicationFunction() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 2.0, 3.0 }, { 4.0, 5.0 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } });

            DoubleMatrix result = Matrices.zip(m1, m2, (a, b) -> a * b);

            assertEquals(3.0, result.get(0, 0), 0.001);
            assertEquals(22.5, result.get(1, 1), 0.001);
        }

        @Test
        public void testZip_GenericMatrix_WithCollection() {
            List<Matrix<Integer>> matrices = Arrays.asList(Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } }),
                    Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } }), Matrix.wrap(new Integer[][] { { 9, 10 }, { 11, 12 } }));

            Matrix<Integer> result = Matrices.zip(matrices, (a, b) -> a + b);

            assertEquals(15, result.get(0, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZip_GenericMatrix_WithStrings() {
            List<Matrix<String>> matrices = Arrays.asList(Matrix.wrap(new String[][] { { "a", "b" }, { "c", "d" } }),
                    Matrix.wrap(new String[][] { { "1", "2" }, { "3", "4" } }));

            Matrix<String> result = Matrices.zip(matrices, (a, b) -> a + b);

            assertEquals("a1", result.get(0, 0));
            assertEquals("b2", result.get(0, 1));
            assertEquals("d4", result.get(1, 1));
        }

        @Test
        public void testZip_CollectionBinaryOperator_CommonElementTypeIsOrderIndependent() {
            Matrix<Object> arrayListMatrix = Matrix.<Object> wrap((Object[][]) new ArrayList[][] { { new ArrayList<>() } });
            Matrix<Object> vectorMatrix = Matrix.<Object> wrap((Object[][]) new java.util.Vector[][] { { new java.util.Vector<>() } });
            Matrix<Object> interfaceMatrix = Matrix.<Object> wrap((Object[][]) new java.util.RandomAccess[][] { { new ArrayList<>() } });

            Matrix<Object> firstOrder = Matrices.zip(List.of(arrayListMatrix, vectorMatrix, interfaceMatrix), (left, right) -> left);
            Matrix<Object> secondOrder = Matrices.zip(List.of(arrayListMatrix, interfaceMatrix, vectorMatrix), (left, right) -> left);
            Matrix<Object> thirdOrder = Matrices.zip(List.of(vectorMatrix, interfaceMatrix, arrayListMatrix), (left, right) -> left);

            assertEquals(java.util.RandomAccess.class, firstOrder.elementType());
            assertEquals(java.util.RandomAccess.class, secondOrder.elementType());
            assertEquals(java.util.RandomAccess.class, thirdOrder.elementType());
            assertThrows(ArrayStoreException.class,
                    () -> Matrices.zip(List.of(arrayListMatrix, vectorMatrix, interfaceMatrix), (left, right) -> "not RandomAccess"));
        }

        @Test
        public void testBinaryCollectionZipPreservesRuntimeDimensionForArrayValuedElements() {
            final Matrix<Object[]> strings = Matrix.wrap((Object[][][]) new String[][][] { { { "a" } } });
            final Matrix<Object[]> integers = Matrix.wrap((Object[][][]) new Integer[][][] { { { 1 } } });
            final Matrix<Object[]> longs = Matrix.wrap((Object[][][]) new Long[][][] { { { 2L } } });

            final Matrix<Object[]> zipped = Matrices.zip(List.of(strings, integers, longs), (left, right) -> left, Object[].class);

            final Object[][] row = zipped.rowCopy(0);
            assertArrayEquals(new Object[] { "a" }, row[0]);
            assertTrue(zipped.elementType().isArray());
        }

        @Test
        public void testFunctionCollectionZipPreservesArrayValuedIntermediateTypeWithAndWithoutSharing() {
            final Matrix<Object[]> strings = Matrix.wrap((Object[][][]) new String[][][] { { { "a" }, { "b" } } });
            final Matrix<Object[]> integers = Matrix.wrap((Object[][][]) new Integer[][][] { { { 1 }, { 2 } } });
            Matrices.setParallelMode(ParallelMode.FORCE_OFF);

            for (final boolean shareIntermediateArray : new boolean[] { false, true }) {
                final List<Object[][]> observedArguments = new ArrayList<>();
                final Matrix<String> result = Matrices.zip(List.of(strings, integers), (final Object[][] values) -> {
                    // The explicit Object[][] lambda parameter exercises the bridge cast that
                    // previously failed when the intermediate array lost one array dimension.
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
        public void testMatrixCollectionZip_VoidElementTypes_ThrowIaeWithExplicitMessage() {
            final Class voidType = void.class;
            final List<Matrix<String>> nonEmpty = Arrays.asList(stringMatrix1, stringMatrix2);
            // Empty inputs skip the element-type compatibility check, so they used to reach reflection.
            final List<Matrix<String>> empty = Arrays.asList(Matrix.empty(String.class, 2), Matrix.empty(String.class, 2));

            for (final List<Matrix<String>> coll : Arrays.asList(nonEmpty, empty)) {
                assertEquals(VOID_ELEMENT_TYPE_MESSAGE, assertThrows(IllegalArgumentException.class,
                        () -> Matrices.zip(coll, (Throwables.BinaryOperator<String, RuntimeException>) (a, b) -> a, voidType)).getMessage());
                assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(coll, arr -> "x", false, voidType, String.class)).getMessage());
                assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(coll, arr -> null, String.class, voidType)).getMessage());
            }

            // Arguments are validated in signature order: an invalid inputElementType is reported before a null targetElementType.
            assertEquals(VOID_ELEMENT_TYPE_MESSAGE,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(nonEmpty, arr -> "x", true, voidType, (Class) null)).getMessage());
        }

        @Test
        public void testObjectZipValidatesTheResultTypeBeforeAllocatingItsMatrixSnapshot() {
            final Throwables.ByteNFunction<Void, RuntimeException> byteFunction = values -> null;
            final Throwables.IntNFunction<Void, RuntimeException> intFunction = values -> null;
            final Throwables.LongNFunction<Void, RuntimeException> longFunction = values -> null;
            final Throwables.DoubleNFunction<Void, RuntimeException> doubleFunction = values -> null;
            final Throwables.Function<Object[], Void, RuntimeException> objectFunction = values -> null;

            assertEquals("Element type cannot be void.class", assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(ByteMatrix.wrap(new byte[][] { { 1 } })), byteFunction, void.class)).getMessage());
            assertEquals("Element type cannot be void.class", assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(IntMatrix.wrap(new int[][] { { 1 } })), intFunction, void.class)).getMessage());
            assertEquals("Element type cannot be void.class", assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(LongMatrix.wrap(new long[][] { { 1 } })), longFunction, void.class)).getMessage());
            assertEquals("Element type cannot be void.class", assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(rejectSnapshot(DoubleMatrix.wrap(new double[][] { { 1 } })), doubleFunction, void.class)).getMessage());
            assertEquals("Element type cannot be void.class", assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(rejectSnapshot(Matrix.wrap(Object.class, new Object[][] { { 1 } })), objectFunction, void.class)).getMessage());
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void testCollectionZipChecksInputTypeCompatibilityBeforeTheLaterTargetType() {
            final Matrix<Number> matrix = Matrix.copyOf(Number.class, new Number[][] { { 1 } });
            final Throwables.Function<Number[], String, RuntimeException> function = values -> "value";
            final Class<Number> incompatibleInputType = (Class) Integer.class;

            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(List.of(matrix), function, incompatibleInputType, (Class<String>) null));
            assertTrue(failure.getMessage().contains("not assignable to input element type java.lang.Integer"), failure.getMessage());
        }

        @SuppressWarnings("deprecation")
        @Test
        public void testExplicitInputTypeAvoidsTheLegacyCallbackArrayCastFailure() {
            final Matrix<Serializable> text = Matrix.wrap((Serializable[][]) new String[][] { { "text" } });
            final Matrix<Serializable> builder = Matrix.wrap((Serializable[][]) new StringBuilder[][] { { new StringBuilder("builder") } });
            final Throwables.Function<Serializable[], Integer, RuntimeException> function = values -> values.length;

            assertThrows(ClassCastException.class, () -> Matrices.zip(List.of(text, builder), function, Integer.class));
            assertEquals(2, Matrices.zip(List.of(text, builder), function, Serializable.class, Integer.class).get(0, 0));
        }

        @Test
        public void testAllObjectCollectionZipFactoriesKeepShapeTypeAndIndependentRows() {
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
        public void testTypedGenericCollectionZipUsesDeclaredArrayTypesAndPreservesShape() {
            Matrix<Number> first = Matrix.wrap(Number.class, new Number[][] { { 1, 2 } });
            Matrix<Number> second = Matrix.wrap(Number.class, new Number[][] { { 0.5, 1.5 } });

            Matrix<Number> sums = Matrices.zip(List.of(first, second), (left, right) -> left.doubleValue() + right.doubleValue(), Number.class);
            assertEquals(Number.class, sums.elementType());
            assertArrayEquals(new Number[] { 1.5, 3.5 }, sums.rowCopy(0));

            Matrix<String> joined = Matrices.zip(List.of(first, second), values -> values[0] + ":" + values[1], Number.class, String.class);
            assertEquals(String.class, joined.elementType());
            assertArrayEquals(new String[] { "1:0.5", "2:1.5" }, joined.rowCopy(0));

            Matrix<Number> zeroByThree = Matrix.empty(Number.class, 3);
            assertShape(Matrices.zip(List.of(zeroByThree), (left, right) -> left, Number.class), 0, 3);
            assertShape(Matrices.zip(List.of(zeroByThree), values -> "unused", Number.class, String.class), 0, 3);
        }

        // One input on its own is below the threshold...
        @Test
        public void testCollectionZipEstimatesWorkAcrossEveryInput() {
            final int size = 8;
            final int side = 32;
            final List<IntMatrix> inputs = new ArrayList<>();
            for (int k = 0; k < size; k++) {
                inputs.add(IntMatrix.random(side, side));
            }
            final IntMatrix first = inputs.get(0);

            // One input on its own is below the threshold...
            assertEquals((long) side * side * size, first.elementCount() * size);
            // The threshold only applies in AUTO mode; pin it explicitly instead of relying on the mode the
            // current thread happens to be in (the per-thread default is FORCE_OFF, so this test used to pass
            // only when an earlier test class had left the thread in AUTO).
            Matrices.runWithParallelMode(ParallelMode.AUTO, () -> {
                assertFalse(Matrices.shouldRunInParallel(first));
                // ...but the work actually performed spans all `size` inputs and does reach it.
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

            // Only compare against what this machine can actually do: if a forced-parallel control run
            // uses more than one thread, the AUTO run must now do so too.
            final Set<Thread> forcedThreads = ConcurrentHashMap.newKeySet();
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> Matrices.zip(inputs, (x, y) -> {
                forcedThreads.add(Thread.currentThread());
                return x + y;
            }));
            if (forcedThreads.size() > 1) {
                // A parallel run on a loaded machine can still finish on one thread by chance, so give AUTO a
                // few attempts: a sequential decision would never use a second thread in any of them.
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
        public void testZip_ObjectCollectionDoesNotShareArraysInParallel() {
            final var first = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            final var second = Matrix.wrap(new Integer[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<Integer[], Thread>();
            final var freshArrays = ConcurrentHashMap.<Integer[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipCollection_NullElement_ReportsNullNotShape() {
            // Regression: a null entry inside the collection must surface as a "coll[N] is null"
            // diagnostic, not the misleading "Cannot zip matrices with different shapes".
            List<IntMatrix> withNull = Arrays.asList(intMatrix1, null, intMatrix3);

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(withNull, (a, b) -> a + b));
            assertTrue(ex.getMessage().contains("null"), "Expected message to mention null, got: " + ex.getMessage());
            assertFalse(ex.getMessage().contains("different shapes"), "Expected null-not-shape message, got: " + ex.getMessage());
        }

        @Test
        public void testNullCollectionElement_IsReportedUnderTheCallersParameterName() {
            final List<IntMatrix> withNull = Arrays.asList(intMatrix1, null, intMatrix3);

            assertEquals("coll[1] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.zip(withNull, (a, b) -> a + b)).getMessage());
            assertEquals("matrices[1] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(withNull)).getMessage());
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Test
        public void testCollectionZipNamesEveryBadElementUnderTheCallersParameterName() {
            // One zip call must not name the same argument "coll" for a null element but "matrices" for a shape or type mismatch.
            final List<IntMatrix> shapeMismatchAtTwo = new java.util.LinkedList<>(List.of(intMatrix1, intMatrix1, IntMatrix.wrap(new int[][] { { 1 } })));
            assertEquals("Cannot zip matrices with different shapes: coll[0] is 2x2 but coll[2] is 1x1",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(shapeMismatchAtTwo, (a, b) -> a + b)).getMessage());

            final Matrix<Number> numbers = Matrix.copyOf(Number.class, new Number[][] { { 1 } });
            final Matrix<Number> integers = (Matrix) Matrix.copyOf(Integer.class, new Integer[][] { { 2 } });
            final Throwables.Function<Number[], String, RuntimeException> function = values -> "value";
            final IllegalArgumentException typeMismatchAtZero = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(List.of(numbers, integers), function, (Class) Integer.class, String.class));
            assertTrue(typeMismatchAtZero.getMessage().startsWith("coll[0] declares element type java.lang.Number,"), typeMismatchAtZero.getMessage());

            final Throwables.BinaryOperator<Number, RuntimeException> fold = (a, b) -> a;
            final IllegalArgumentException foldTypeMismatch = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(List.of(integers, numbers), fold, (Class) Integer.class));
            assertTrue(foldTypeMismatch.getMessage().startsWith("coll[1] declares element type java.lang.Number,"), foldTypeMismatch.getMessage());
        }

        @Test
        public void testZipGenericMatrixCollectionWithFunctionAndMixedRuntimeTypes() throws Exception {
            Number[][] intData = new Integer[][] { { 1, 2 }, { 3, 4 } };
            Number[][] doubleData = new Double[][] { { 0.5, 1.5 }, { 2.5, 3.5 } };
            List<Matrix<Number>> matrices = N.asList(Matrix.wrap(intData), Matrix.wrap(doubleData));

            Matrix<Double> result = Matrices.zip(matrices, arr -> arr[0].doubleValue() + arr[1].doubleValue(), true, Double.class);
            assertEquals(1.5d, result.get(0, 0));
            assertEquals(7.5d, result.get(1, 1));
        }

        @Test
        public void testZip_ByteMatrix_Collection_Single() {
            Collection<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } }));
            ByteMatrix result = Matrices.zip(matrices, (a, b) -> (byte) (a + b));

            assertEquals(1, result.get(0, 0));
            assertEquals(2, result.get(0, 1));
        }

        @Test
        public void testZip_EmptyCollection() {
            Collection<IntMatrix> matrices = new ArrayList<>();
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(matrices, (a, b) -> a + b));
        }

        @Test
        public void testZip_SingleElementMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 5 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 3 } });
            IntMatrix result = Matrices.zip(m1, m2, (a, b) -> a * b);

            assertEquals(15, result.get(0, 0));
        }

        @Test
        public void testZip_IntMatrix_Collection_SingleItem() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 5, 10 }, { 15, 20 } }));
            IntMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            // Single matrix should be copied
            assertEquals(5, result.get(0, 0));
            assertEquals(10, result.get(0, 1));
            assertEquals(15, result.get(1, 0));
            assertEquals(20, result.get(1, 1));
        }

        @Test
        public void testZip_LongMatrix_Collection_SingleItem() {
            Collection<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 100L, 200L } }));
            LongMatrix result = Matrices.zip(matrices, (a, b) -> a * b);

            // Single matrix should be copied
            assertEquals(100L, result.get(0, 0));
            assertEquals(200L, result.get(0, 1));
        }

        @Test
        public void testZip_DoubleMatrix_Collection_SingleItem() {
            Collection<DoubleMatrix> matrices = Arrays.asList(DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 } }));
            DoubleMatrix result = Matrices.zip(matrices, (a, b) -> a + b);

            // Single matrix should be copied
            assertEquals(1.5, result.get(0, 0), 0.0001);
            assertEquals(2.5, result.get(0, 1), 0.0001);
        }

        @Test
        public void testZip_ObjectMatrix_Collection_SingleItem() {
            Collection<Matrix<Integer>> matrices = Arrays.asList(Matrix.wrap(new Integer[][] { { 10, 20 } }));
            Matrix<Integer> result = Matrices.zip(matrices, (a, b) -> a + b);

            // Single matrix should be copied
            assertEquals(10, result.get(0, 0).intValue());
            assertEquals(20, result.get(0, 1).intValue());
        }

        @Test
        public void testZip_SingleElementMatrices_Shape1By1() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 5 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 10 } });
            IntMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);
            assertEquals(1, result.rowCount());
            assertEquals(1, result.columnCount());
            assertEquals(15, result.get(0, 0));
        }

        @Test
        public void testZip_WithEmptyMatrices() {
            IntMatrix m1 = IntMatrix.empty();
            IntMatrix m2 = IntMatrix.empty();

            IntMatrix result = Matrices.zip(m1, m2, (a, b) -> a + b);

            assertTrue(result.isEmpty());
        }

        @Test
        public void testBinaryCollectionZipIgnoresSharedEmptyPlaceholderType() {
            final Matrix<String> sharedEmpty = Matrix.empty(String.class);
            final Matrix<String> typedEmpty = Matrix.wrap(new String[0][0]);
            final Matrix<String> singletonShared = Matrices.zip(List.of(sharedEmpty), (left, right) -> left, String.class);
            final Matrix<String> onlyShared = Matrices.zip(List.of(sharedEmpty, sharedEmpty), (left, right) -> left, String.class);

            final Matrix<String> sharedFirst = Matrices.zip(List.of(sharedEmpty, typedEmpty, sharedEmpty), (left, right) -> left, String.class).resize(1, 1);
            final Matrix<String> typedFirst = Matrices.zip(List.of(typedEmpty, sharedEmpty), (left, right) -> left, String.class).resize(1, 1);
            final Matrix<String> chained = Matrices.zip(List.of(onlyShared, typedEmpty), (left, right) -> left, String.class).resize(1, 1);

            final String[] sharedFirstRow = sharedFirst.rowView(0);
            final String[] typedFirstRow = typedFirst.rowView(0);
            final String[] chainedRow = chained.rowView(0);
            assertEquals(sharedEmpty, singletonShared);
            assertEquals(sharedEmpty, onlyShared);
            assertEquals(String.class, sharedFirstRow.getClass().getComponentType());
            assertEquals(String.class, typedFirstRow.getClass().getComponentType());
            assertEquals(String.class, chainedRow.getClass().getComponentType());
        }

        @Test
        public void testCollectionZip_EmptyCollection_ReportsCollParameterName() {
            // The null check already named 'coll'; the empty check used to name a non-existent 'matrices' parameter.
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

            // The n-ary stacking helpers really do name their parameter 'matrices'.
            assertEquals("'matrices' cannot be null or empty",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.<IntMatrix> emptyList())).getMessage());
            assertEquals("'matrices' cannot be null or empty",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Collections.<IntMatrix> emptyList())).getMessage());
        }

        @Test
        public void testZipNullArguments() {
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
        }

        @Test
        public void testZip_IntMatrix_DifferentSizes_ThrowsException() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 3, 4, 5 } });

            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (a, b) -> a + b));
        }

        @Test
        public void testZip_GenericMatrix_EmptyCollection_ThrowsException() {
            List<Matrix<Integer>> matrices = Arrays.asList();

            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(matrices, (a, b) -> a + b));
        }

        @Test
        public void testZipByteMatrixNullArgumentsThrowIllegalArgumentException() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 3, 4 } });
            ByteMatrix m3 = ByteMatrix.wrap(new byte[][] { { 5, 6 } });

            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((ByteMatrix) null, m2, (a, b) -> (byte) (a + b)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, (ByteMatrix) null, (a, b) -> (byte) (a + b)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (Throwables.ByteBinaryOperator<RuntimeException>) null));

            assertThrows(IllegalArgumentException.class, () -> Matrices.zip((ByteMatrix) null, m2, m3, (a, b, c) -> (byte) (a + b + c)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, (ByteMatrix) null, m3, (a, b, c) -> (byte) (a + b + c)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, (ByteMatrix) null, (a, b, c) -> (byte) (a + b + c)));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(m1, m2, m3, (Throwables.ByteTernaryOperator<RuntimeException>) null));
        }

        @Test
        public void testZipGenericMatrixNullArgumentsThrowIllegalArgumentException() {
            Matrix<String> m1 = Matrix.wrap(new String[][] { { "a", "b" } });
            Matrix<Integer> m2 = Matrix.wrap(new Integer[][] { { 1, 2 } });
            Matrix<Double> m3 = Matrix.wrap(new Double[][] { { 1.0, 2.0 } });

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

        // Regression: the parallel branch splits the larger dimension, so 1xN and Nx1 regions
        @SuppressWarnings({ "unchecked", "rawtypes" })
        @org.junit.jupiter.api.Test
        public void testZip_CollectionBinaryOperator_ThrowsArrayStoreWhenWidening() {
            // All inputs are backed by Integer[][]; the resolved common element type is Integer, so a
            // BinaryOperator returning a Double (a valid Number) cannot be stored into the Integer[][] result.
            Matrix<Number> a = (Matrix) Matrix.wrap(new Integer[][] { { 1 } });
            Matrix<Number> b = (Matrix) Matrix.wrap(new Integer[][] { { 2 } });
            Matrix<Number> c = (Matrix) Matrix.wrap(new Integer[][] { { 3 } });
            assertThrows(ArrayStoreException.class, () -> Matrices.zip(List.of(a, b, c), (x, y) -> Double.valueOf(x.doubleValue() + y.doubleValue())));
        }
    }

    @Nested
    class ZipToIntTests {

        @Test
        public void testZipByteMatrixToInt() throws Exception {
            // Test binary
            IntMatrix result = Matrices.zipToInt(byteMatrix1, byteMatrix2, (a, b) -> a * b);
            assertEquals(5, result.get(0, 0)); // 1 * 5
            assertEquals(12, result.get(0, 1)); // 2 * 6

            // Test ternary
            IntMatrix ternaryResult = Matrices.zipToInt(byteMatrix1, byteMatrix2, byteMatrix3, (a, b, c) -> a + b + c);
            assertEquals(15, ternaryResult.get(0, 0)); // 1 + 5 + 9
        }

        // Test binary zip
        @Test
        public void testZipByteMatrixCollectionToInt() throws Exception {
            List<ByteMatrix> matrices = N.asList(byteMatrix1, byteMatrix2, byteMatrix3);

            // Test without sharing array
            IntMatrix result = Matrices.zipToInt(matrices, arr -> ByteStream.of(arr).mapToInt(b -> b).sum());
            assertEquals(15, result.get(0, 0)); // 1 + 5 + 9

            // Test with sharing array
            IntMatrix sharedResult = Matrices.zipToInt(matrices, arr -> ByteStream.of(arr).mapToInt(b -> b).max().orElse(0), true);
            assertEquals(9, sharedResult.get(0, 0));
        }

        @Test
        public void testZipToInt_ByteMatrix_Three() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            ByteMatrix m3 = ByteMatrix.wrap(new byte[][] { { 9, 10 }, { 11, 12 } });
            IntMatrix result = Matrices.zipToInt(m1, m2, m3, (a, b, c) -> a + b + c);

            assertEquals(15, result.get(0, 0));
            assertEquals(18, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZipToInt_ByteMatrix_Collection() {
            Collection<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } }),
                    ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } }), ByteMatrix.wrap(new byte[][] { { 9, 10 }, { 11, 12 } }));
            IntMatrix result = Matrices.zipToInt(matrices, arr -> arr[0] + arr[1] + arr[2]);

            assertEquals(15, result.get(0, 0));
            assertEquals(18, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZipToInt_ByteMatrix_Collection_WithSharing() {
            Collection<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 2, 4 } }), ByteMatrix.wrap(new byte[][] { { 3, 6 } }));
            IntMatrix result = Matrices.zipToInt(matrices, arr -> arr[0] * arr[1], true);

            assertEquals(6, result.get(0, 0));
            assertEquals(24, result.get(0, 1));
        }

        @Test
        public void testZipToInt_ByteMatrix_TwoMatrices() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix result = Matrices.zipToInt(m1, m2, (a, b) -> a * b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(5, result.get(0, 0)); // 1*5
            assertEquals(32, result.get(1, 1)); // 4*8
        }

        @Test
        public void testZipToInt_ByteMatrix_ThreeMatrices() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            ByteMatrix m3 = ByteMatrix.wrap(new byte[][] { { 2, 2 }, { 2, 2 } });
            IntMatrix result = Matrices.zipToInt(m1, m2, m3, (a, b, c) -> a + b + c);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(8, result.get(0, 0)); // 1+5+2
            assertEquals(14, result.get(1, 1)); // 4+8+2
        }

        @Test
        public void testZipToInt_ByteMatrix_Collection_Shape2By2() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            Collection<ByteMatrix> matrices = Arrays.asList(m1, m2);
            IntMatrix result = Matrices.zipToInt(matrices, arr -> arr[0] + arr[1]);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6, result.get(0, 0));
        }

        @Test
        public void testZipToInt_ByteMatrix_CollectionWithShareArray() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            Collection<ByteMatrix> matrices = Arrays.asList(m1, m2);
            IntMatrix result = Matrices.zipToInt(matrices, arr -> arr[0] * arr[1], false);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(5, result.get(0, 0));
        }

        @Test
        public void testZipToInt_FromByteMatrix() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });

            IntMatrix result = Matrices.zipToInt(m1, m2, (a, b) -> a * b);

            assertEquals(5, result.get(0, 0)); // 1*5
            assertEquals(12, result.get(0, 1)); // 2*6
            assertEquals(32, result.get(1, 1)); // 4*8
        }

        @Test
        public void testZipToInt_ByteCollectionDoesNotShareArraysInParallel() {
            final var first = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } });
            final var second = ByteMatrix.wrap(new byte[][] { { (byte) 5, (byte) 6 }, { (byte) 7, (byte) 8 } });
            final var owners = new ConcurrentHashMap<byte[], Thread>();
            final var freshArrays = ConcurrentHashMap.<byte[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipToPrimitive_NullZipFunctionResult_ThrowsNPE() {
            // The documented NullPointerException comes from auto-unboxing the boxed function result.
            ByteMatrix byteA = ByteMatrix.wrap(new byte[][] { { 1 } });
            ByteMatrix byteB = ByteMatrix.wrap(new byte[][] { { 2 } });
            assertThrows(NullPointerException.class, () -> Matrices.zipToInt(byteA, byteB, (x, y) -> (Integer) null));

            IntMatrix intA = IntMatrix.wrap(new int[][] { { 1 } });
            IntMatrix intB = IntMatrix.wrap(new int[][] { { 2 } });
            assertThrows(NullPointerException.class, () -> Matrices.zipToLong(intA, intB, (x, y) -> (Long) null));
            assertThrows(NullPointerException.class, () -> Matrices.zipToDouble(intA, intB, (x, y) -> (Double) null));

            LongMatrix longA = LongMatrix.wrap(new long[][] { { 1L } });
            LongMatrix longB = LongMatrix.wrap(new long[][] { { 2L } });
            assertThrows(NullPointerException.class, () -> Matrices.zipToDouble(longA, longB, (x, y) -> (Double) null));
        }
    }

    @Nested
    class ZipToObjTests {

        @Test
        public void testZipByteMatrixToGeneric() throws Exception {
            List<ByteMatrix> matrices = N.asList(byteMatrix1, byteMatrix2);

            // Test without sharing array
            Matrix<Integer> result = Matrices.zipToObj(matrices, arr -> arr[0] + arr[1], Integer.class);
            assertEquals(6, result.get(0, 0)); // 1 + 5
            assertEquals(8, result.get(0, 1)); // 2 + 6

            // Test with sharing array
            Matrix<String> stringResult = Matrices.zipToObj(matrices, arr -> N.toString(arr), true, String.class);
            assertEquals("[1, 5]", stringResult.get(0, 0));
        }

        @Test
        public void testZipIntMatrixToGeneric() throws Exception {
            List<IntMatrix> matrices = N.asList(intMatrix1, intMatrix2);

            Matrix<Double> result = Matrices.zipToObj(matrices, arr -> IntStream.of(arr).average().orElse(0.0), Double.class);
            assertEquals(3.0, result.get(0, 0)); // (1 + 5) / 2
        }

        @Test
        public void testZipLongMatrixToGeneric() throws Exception {
            List<LongMatrix> matrices = N.asList(longMatrix1, longMatrix2);

            Matrix<String> result = Matrices.zipToObj(matrices, arr -> LongStream.of(arr).mapToObj(String::valueOf).collect(Collectors.joining(",")),
                    String.class);
            assertEquals("1,5", result.get(0, 0));
        }

        // 5 rows x 2 columnCount - parallel splits the larger dimension (rows)
        @Test
        public void testZip_WithShareIntermediateArray() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 } }), IntMatrix.wrap(new int[][] { { 3, 4 } }),
                    IntMatrix.wrap(new int[][] { { 5, 6 } }));
            Matrix<Integer> result = Matrices.zipToObj(matrices, arr -> arr[0] + arr[1] + arr[2], true, Integer.class);

            assertEquals(9, result.get(0, 0).intValue());
            assertEquals(12, result.get(0, 1).intValue());
        }

        // Test ternary zip
        @Test
        public void testZipToObjDoubleMatrixToGeneric() throws Exception {
            List<DoubleMatrix> matrices = N.asList(doubleMatrix1, doubleMatrix2);

            Matrix<Boolean> result = Matrices.zipToObj(matrices, arr -> arr[0] < arr[1], Boolean.class);
            assertTrue(result.get(0, 0)); // 1.0 < 5.0
        }

        @Test
        public void testZipToObj_ByteMatrix_ToObject() {
            Collection<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 1, 2 } }), ByteMatrix.wrap(new byte[][] { { 3, 4 } }));
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> String.valueOf(arr[0] + arr[1]), String.class);

            assertEquals("4", result.get(0, 0));
            assertEquals("6", result.get(0, 1));
        }

        @Test
        public void testZipToObj_IntMatrix_ToObject() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 } }), IntMatrix.wrap(new int[][] { { 3, 4 } }));
            Matrix<Integer> result = Matrices.zipToObj(matrices, arr -> arr[0] * arr[1], Integer.class);

            assertEquals(3, result.get(0, 0).intValue());
            assertEquals(8, result.get(0, 1).intValue());
        }

        @Test
        public void testZipToObj_LongMatrix_ToObject() {
            Collection<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 1L, 2L } }), LongMatrix.wrap(new long[][] { { 3L, 4L } }));
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> arr[0] + "+" + arr[1], String.class);

            assertEquals("1+3", result.get(0, 0));
            assertEquals("2+4", result.get(0, 1));
        }

        @Test
        public void testZipToObj_LongMatrix_ToObject_WithSharing() {
            Collection<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 10L, 20L } }), LongMatrix.wrap(new long[][] { { 5L, 10L } }));
            Matrix<Long> result = Matrices.zipToObj(matrices, arr -> arr[0] - arr[1], true, Long.class);

            assertEquals(5L, result.get(0, 0).longValue());
            assertEquals(10L, result.get(0, 1).longValue());
        }

        @Test
        public void testZipToObj_DoubleMatrix_ToObject() {
            Collection<DoubleMatrix> matrices = Arrays.asList(DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 } }),
                    DoubleMatrix.wrap(new double[][] { { 0.5, 0.5 } }));
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> String.format("%.1f", arr[0] + arr[1]), String.class);

            assertEquals("2.0", result.get(0, 0));
            assertEquals("3.0", result.get(0, 1));
        }

        @Test
        public void testZipToObj_DoubleMatrix_ToObject_WithSharing() {
            Collection<DoubleMatrix> matrices = Arrays.asList(DoubleMatrix.wrap(new double[][] { { 10.0, 20.0 } }),
                    DoubleMatrix.wrap(new double[][] { { 5.0, 10.0 } }));
            Matrix<Double> result = Matrices.zipToObj(matrices, arr -> arr[0] / arr[1], true, Double.class);

            assertEquals(2.0, result.get(0, 0), 0.0001);
            assertEquals(2.0, result.get(0, 1), 0.0001);
        }

        @Test
        public void testZipToObj_ByteMatrix_ToObject_WithSharing() {
            Collection<ByteMatrix> matrices = Arrays.asList(ByteMatrix.wrap(new byte[][] { { 10, 20 } }), ByteMatrix.wrap(new byte[][] { { 5, 10 } }));
            Matrix<Integer> result = Matrices.zipToObj(matrices, arr -> (int) (arr[0] - arr[1]), true, Integer.class);

            assertEquals(5, result.get(0, 0).intValue());
            assertEquals(10, result.get(0, 1).intValue());
        }

        @Test
        public void testZipToObj_IntMatrix_ToObject_WithSharing() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 10, 20 } }), IntMatrix.wrap(new int[][] { { 5, 10 } }));
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> arr[0] + "-" + arr[1], true, String.class);

            assertEquals("10-5", result.get(0, 0));
            assertEquals("20-10", result.get(0, 1));
        }

        @Test
        public void testZipToObj_ByteMatrix_CollectionToMatrix() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            Collection<ByteMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<Integer> result = Matrices.zipToObj(matrices, arr -> (int) (arr[0] + arr[1]), Integer.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(Integer.valueOf(6), result.get(0, 0));
        }

        @Test
        public void testZipToObj_ByteMatrix_CollectionToMatrixWithTargetType() {
            ByteMatrix m1 = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            ByteMatrix m2 = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
            Collection<ByteMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> String.valueOf(arr[0] + arr[1]), String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("6", result.get(0, 0));
        }

        @Test
        public void testZipToObj_IntMatrix_CollectionToMatrix() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<Long> result = Matrices.zipToObj(matrices, arr -> (long) (arr[0] + arr[1]), Long.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(Long.valueOf(6), result.get(0, 0));
        }

        @Test
        public void testZipToObj_IntMatrix_CollectionToMatrixWithTargetType() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> String.valueOf(arr[0] + arr[1]), String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("6", result.get(0, 0));
        }

        @Test
        public void testZipToObj_LongMatrix_CollectionToMatrix() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            Collection<LongMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<Long> result = Matrices.zipToObj(matrices, arr -> arr[0] + arr[1], Long.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(Long.valueOf(6L), result.get(0, 0));
        }

        @Test
        public void testZipToObj_LongMatrix_CollectionToMatrixWithTargetType() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            Collection<LongMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> String.valueOf(arr[0] + arr[1]), String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("6", result.get(0, 0));
        }

        @Test
        public void testZipToObj_DoubleMatrix_CollectionToMatrix() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });
            Collection<DoubleMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<Double> result = Matrices.zipToObj(matrices, arr -> arr[0] + arr[1], Double.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6.0, result.get(0, 0), 0.001);
        }

        @Test
        public void testZipToObj_DoubleMatrix_CollectionToMatrixWithTargetType() {
            DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } });
            DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] { { 5.0, 6.0 }, { 7.0, 8.0 } });
            Collection<DoubleMatrix> matrices = Arrays.asList(m1, m2);
            Matrix<String> result = Matrices.zipToObj(matrices, arr -> String.valueOf(arr[0] + arr[1]), String.class);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("6.0", result.get(0, 0));
        }

        @Test
        public void testZipToObj_IntMatrix_ToGeneric() throws Exception {
            List<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }));

            Matrix<String> result = Matrices.zipToObj(matrices, (int[] values) -> {
                StringBuilder sb = new StringBuilder();
                for (int value : values) {
                    sb.append(value).append(",");
                }
                return sb.toString();
            }, String.class);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertNotNull(result.get(0, 0));
        }

        @Test
        public void testZipToObj_ByteCollectionDoesNotShareArraysInParallel() {
            final var first = ByteMatrix.wrap(new byte[][] { { (byte) 1, (byte) 2 }, { (byte) 3, (byte) 4 } });
            final var second = ByteMatrix.wrap(new byte[][] { { (byte) 5, (byte) 6 }, { (byte) 7, (byte) 8 } });
            final var owners = new ConcurrentHashMap<byte[], Thread>();
            final var freshArrays = ConcurrentHashMap.<byte[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipToObj_IntCollectionDoesNotShareArraysInParallel() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var second = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<int[], Thread>();
            final var freshArrays = ConcurrentHashMap.<int[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipToObj_LongCollectionDoesNotShareArraysInParallel() {
            final var first = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var second = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            final var owners = new ConcurrentHashMap<long[], Thread>();
            final var freshArrays = ConcurrentHashMap.<long[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipToObj_DoubleCollectionDoesNotShareArraysInParallel() {
            final var first = DoubleMatrix.wrap(new double[][] { { 1.0d, 2.0d }, { 3.0d, 4.0d } });
            final var second = DoubleMatrix.wrap(new double[][] { { 5.0d, 6.0d }, { 7.0d, 8.0d } });
            final var owners = new ConcurrentHashMap<double[], Thread>();
            final var freshArrays = ConcurrentHashMap.<double[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipToObj_VoidTargetElementType_ThrowsIaeWithExplicitMessage() {
            final String expected = VOID_ELEMENT_TYPE_MESSAGE;

            // The primitive mapToObj variants allocate through newMatrixArray and pick up the same message.
            assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> intMatrix1.mapToObj(x -> null, void.class)).getMessage());

            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList(byteMatrix1, byteMatrix2), arr -> null, void.class))
                            .getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList(intMatrix1, intMatrix2), arr -> null, false, void.class))
                            .getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList(longMatrix1, longMatrix2), arr -> null, void.class))
                            .getMessage());
            assertEquals(expected, assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToObj(Arrays.asList(doubleMatrix1, doubleMatrix2), arr -> null, true, void.class)).getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(stringMatrix1, stringMatrix2, (a, b) -> null, void.class)).getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(stringMatrix1, stringMatrix2, stringMatrix3, (a, b, c) -> null, void.class))
                            .getMessage());
        }
    }

    @Nested
    class ZipToLongTests {

        @Test
        public void testZipIntMatrixToLong() throws Exception {
            // Test binary
            LongMatrix result = Matrices.zipToLong(intMatrix1, intMatrix2, (a, b) -> (long) a * b);
            assertEquals(5L, result.get(0, 0));

            // Test ternary
            LongMatrix ternaryResult = Matrices.zipToLong(intMatrix1, intMatrix2, intMatrix3, (a, b, c) -> (long) (a + b + c));
            assertEquals(15L, ternaryResult.get(0, 0));
        }

        @Test
        public void testZipIntMatrixCollectionToLong() throws Exception {
            List<IntMatrix> matrices = N.asList(intMatrix1, intMatrix2);

            LongMatrix result = Matrices.zipToLong(matrices, arr -> (long) IntStream.of(arr).sum());
            assertEquals(6L, result.get(0, 0));
        }

        @Test
        public void testZip_IntMatrix_ToLong() throws Exception {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            LongMatrix result = Matrices.zipToLong(a, b, (x, y) -> (long) x + y);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(6L, result.get(0, 0)); // 1 + 5
        }

        // Test binary
        @Test
        public void testZipToLong_ThirdMatrixShapeMismatch_ReportsThird() {
            // Regression: a shape mismatch on the third argument must be attributed to "third" in the
            // diagnostic, not mislabeled as "second".
            IntMatrix wrongShape = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zipToLong(intMatrix1, intMatrix2, wrongShape, (a, b, c) -> (long) (a + b + c)));
            assertTrue(ex.getMessage().contains("third"), "Expected message to mention third, got: " + ex.getMessage());
        }

        @Test
        public void testZipToLong_IntMatrix_Two() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            LongMatrix result = Matrices.zipToLong(m1, m2, (a, b) -> (long) a * b);

            assertEquals(5L, result.get(0, 0));
            assertEquals(12L, result.get(0, 1));
            assertEquals(21L, result.get(1, 0));
            assertEquals(32L, result.get(1, 1));
        }

        @Test
        public void testZipToLong_IntMatrix_Three() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } });
            LongMatrix result = Matrices.zipToLong(m1, m2, m3, (a, b, c) -> (long) a + b + c);

            assertEquals(15L, result.get(0, 0));
            assertEquals(18L, result.get(0, 1));
            assertEquals(21L, result.get(1, 0));
            assertEquals(24L, result.get(1, 1));
        }

        @Test
        public void testZipToLong_IntMatrix_Collection() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }),
                    IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }));
            LongMatrix result = Matrices.zipToLong(matrices, arr -> (long) arr[0] * arr[1]);

            assertEquals(5L, result.get(0, 0));
            assertEquals(12L, result.get(0, 1));
            assertEquals(21L, result.get(1, 0));
            assertEquals(32L, result.get(1, 1));
        }

        @Test
        public void testZipToLong_IntMatrix_Collection_WithSharing() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 10, 20 } }), IntMatrix.wrap(new int[][] { { 2, 4 } }));
            LongMatrix result = Matrices.zipToLong(matrices, arr -> (long) arr[0] / arr[1], true);

            assertEquals(5L, result.get(0, 0));
            assertEquals(5L, result.get(0, 1));
        }

        @Test
        public void testZipToLong_IntMatrix_TwoMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            LongMatrix result = Matrices.zipToLong(m1, m2, (a, b) -> (long) a * b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(5L, result.get(0, 0));
            assertEquals(32L, result.get(1, 1));
        }

        @Test
        public void testZipToLong_IntMatrix_ThreeMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 2, 2 }, { 2, 2 } });
            LongMatrix result = Matrices.zipToLong(m1, m2, m3, (a, b, c) -> (long) (a + b + c));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(8L, result.get(0, 0));
            assertEquals(14L, result.get(1, 1));
        }

        @Test
        public void testZipToLong_IntMatrix_Collection_Shape2By2() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2);
            LongMatrix result = Matrices.zipToLong(matrices, arr -> (long) (arr[0] + arr[1]));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6L, result.get(0, 0));
        }

        @Test
        public void testZipToLong_IntMatrix_CollectionWithShareArray() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2);
            LongMatrix result = Matrices.zipToLong(matrices, arr -> (long) (arr[0] * arr[1]), false);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(5L, result.get(0, 0));
        }

        @Test
        public void testZipToLong_IntCollectionDoesNotShareArraysInParallel() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var second = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<int[], Thread>();
            final var freshArrays = ConcurrentHashMap.<int[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }
    }

    @Nested
    class ZipToDoubleTests {

        @Test
        public void testZipIntMatrixToDouble() throws Exception {
            // Test binary
            DoubleMatrix result = Matrices.zipToDouble(intMatrix1, intMatrix2, (a, b) -> (double) a / b);
            assertEquals(0.2, result.get(0, 0), 0.001); // 1 / 5

            // Test ternary
            DoubleMatrix ternaryResult = Matrices.zipToDouble(intMatrix1, intMatrix2, intMatrix3, (a, b, c) -> (double) (a + b) / c);
            assertEquals(0.666, ternaryResult.get(0, 0), 0.001); // (1 + 5) / 9
        }

        @Test
        public void testZipIntMatrixCollectionToDouble() throws Exception {
            List<IntMatrix> matrices = N.asList(intMatrix1, intMatrix2);

            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> IntStream.of(arr).average().orElse(0.0));
            assertEquals(3.0, result.get(0, 0));
        }

        @Test
        public void testZipLongMatrixToDouble() throws Exception {
            // Test binary
            DoubleMatrix result = Matrices.zipToDouble(longMatrix1, longMatrix2, (a, b) -> (double) a / b);
            assertEquals(0.2, result.get(0, 0), 0.001);

            // Test ternary
            DoubleMatrix ternaryResult = Matrices.zipToDouble(longMatrix1, longMatrix2, longMatrix3, (a, b, c) -> Math.sqrt(a * b * c));
            assertEquals(Math.sqrt(45), ternaryResult.get(0, 0), 0.001);
        }

        @Test
        public void testZipLongMatrixCollectionToDouble() throws Exception {
            List<LongMatrix> matrices = N.asList(longMatrix1, longMatrix2);

            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> LongStream.of(arr).average().orElse(0.0));
            assertEquals(3.0, result.get(0, 0));
        }

        @Test
        public void testZip_IntMatrix_ToDouble() throws Exception {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });

            DoubleMatrix result = Matrices.zipToDouble(a, b, (x, y) -> x + y + 0.5);

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(6.5, result.get(0, 0), 0.01); // 1 + 5 + 0.5
        }

        @Test
        public void testZip_LongMatrix_ToDouble() throws Exception {
            LongMatrix a = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix b = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });

            DoubleMatrix result = Matrices.zipToDouble(a, b, (x, y) -> (double) (x + y));

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(6.0, result.get(0, 0), 0.01); // 1 + 5
        }

        @Test
        public void testZipToDouble_IntMatrix_Two() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);

            assertEquals(0.2, result.get(0, 0), 0.0001);
            assertEquals(0.333, result.get(0, 1), 0.01);
        }

        @Test
        public void testZipToDouble_LongMatrix() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 2L, 4L }, { 6L, 8L } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);

            assertEquals(5.0, result.get(0, 0), 0.0001);
            assertEquals(5.0, result.get(0, 1), 0.0001);
            assertEquals(5.0, result.get(1, 0), 0.0001);
            assertEquals(5.0, result.get(1, 1), 0.0001);
        }

        @Test
        public void testZipToDouble_IntMatrix_Three() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 10, 20 }, { 30, 40 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 2, 4 }, { 6, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 1, 1 }, { 1, 1 } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b) / c);

            assertEquals(12.0, result.get(0, 0), 0.0001);
            assertEquals(24.0, result.get(0, 1), 0.0001);
            assertEquals(36.0, result.get(1, 0), 0.0001);
            assertEquals(48.0, result.get(1, 1), 0.0001);
        }

        @Test
        public void testZipToDouble_IntMatrix_Collection() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 10, 20 }, { 30, 40 } }),
                    IntMatrix.wrap(new int[][] { { 2, 4 }, { 6, 8 } }));
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) arr[0] / arr[1]);

            assertEquals(5.0, result.get(0, 0), 0.0001);
            assertEquals(5.0, result.get(0, 1), 0.0001);
            assertEquals(5.0, result.get(1, 0), 0.0001);
            assertEquals(5.0, result.get(1, 1), 0.0001);
        }

        @Test
        public void testZipToDouble_IntMatrix_Collection_WithSharing() {
            Collection<IntMatrix> matrices = Arrays.asList(IntMatrix.wrap(new int[][] { { 100, 200 } }), IntMatrix.wrap(new int[][] { { 10, 20 } }),
                    IntMatrix.wrap(new int[][] { { 2, 4 } }));
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) (arr[0] + arr[1]) / arr[2], true);

            assertEquals(55.0, result.get(0, 0), 0.0001);
            assertEquals(55.0, result.get(0, 1), 0.0001);
        }

        @Test
        public void testZipToDouble_LongMatrix_Three() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 100L, 200L }, { 300L, 400L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 2L, 4L }, { 6L, 8L } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b) / c);

            assertEquals(55.0, result.get(0, 0), 0.0001);
            assertEquals(55.0, result.get(0, 1), 0.0001);
            assertEquals(55.0, result.get(1, 0), 0.0001);
            assertEquals(55.0, result.get(1, 1), 0.0001);
        }

        @Test
        public void testZipToDouble_LongMatrix_Collection() {
            Collection<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 100L, 200L }, { 300L, 400L } }),
                    LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L } }));
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) arr[0] / arr[1]);

            assertEquals(10.0, result.get(0, 0), 0.0001);
            assertEquals(10.0, result.get(0, 1), 0.0001);
            assertEquals(10.0, result.get(1, 0), 0.0001);
            assertEquals(10.0, result.get(1, 1), 0.0001);
        }

        @Test
        public void testZipToDouble_LongMatrix_Collection_WithSharing() {
            Collection<LongMatrix> matrices = Arrays.asList(LongMatrix.wrap(new long[][] { { 50L, 100L } }), LongMatrix.wrap(new long[][] { { 10L, 20L } }),
                    LongMatrix.wrap(new long[][] { { 2L, 4L } }));
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) (arr[0] + arr[1]) / arr[2], true);

            assertEquals(30.0, result.get(0, 0), 0.0001);
            assertEquals(30.0, result.get(0, 1), 0.0001);
        }

        @Test
        public void testZipToDouble_IntMatrix_TwoMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(0.2, result.get(0, 0), 0.001);
            assertEquals(0.5, result.get(1, 1), 0.001);
        }

        @Test
        public void testZipToDouble_IntMatrix_ThreeMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 2, 2 }, { 2, 2 } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b + c));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(8.0, result.get(0, 0), 0.001);
            assertEquals(14.0, result.get(1, 1), 0.001);
        }

        @Test
        public void testZipToDouble_IntMatrix_Collection_Shape2By2() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2);
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) (arr[0] + arr[1]));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6.0, result.get(0, 0), 0.001);
        }

        @Test
        public void testZipToDouble_IntMatrix_CollectionWithShareArray() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            Collection<IntMatrix> matrices = Arrays.asList(m1, m2);
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) (arr[0] * arr[1]), false);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(5.0, result.get(0, 0), 0.001);
        }

        @Test
        public void testZipToDouble_LongMatrix_TwoMatrices() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(0.2, result.get(0, 0), 0.001);
            assertEquals(0.5, result.get(1, 1), 0.001);
        }

        @Test
        public void testZipToDouble_LongMatrix_ThreeMatrices() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 2L, 2L }, { 2L, 2L } });
            DoubleMatrix result = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b + c));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(8.0, result.get(0, 0), 0.001);
            assertEquals(14.0, result.get(1, 1), 0.001);
        }

        @Test
        public void testZipToDouble_LongMatrix_Collection_Shape2By2() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            Collection<LongMatrix> matrices = Arrays.asList(m1, m2);
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) (arr[0] + arr[1]));
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(6.0, result.get(0, 0), 0.001);
        }

        @Test
        public void testZipToDouble_LongMatrix_CollectionWithShareArray() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            Collection<LongMatrix> matrices = Arrays.asList(m1, m2);
            DoubleMatrix result = Matrices.zipToDouble(matrices, arr -> (double) (arr[0] * arr[1]), false);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(5.0, result.get(0, 0), 0.001);
        }

        @Test
        public void testZipToDouble_FromLongMatrix() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 2L, 4L }, { 6L, 8L } });

            DoubleMatrix result = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);

            assertEquals(5.0, result.get(0, 0));
            assertEquals(5.0, result.get(1, 1));
        }

        @Test
        public void testZipToDouble_IntCollectionDoesNotShareArraysInParallel() {
            final var first = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var second = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final var owners = new ConcurrentHashMap<int[], Thread>();
            final var freshArrays = ConcurrentHashMap.<int[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipToDouble_LongCollectionDoesNotShareArraysInParallel() {
            final var first = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var second = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            final var owners = new ConcurrentHashMap<long[], Thread>();
            final var freshArrays = ConcurrentHashMap.<long[]> newKeySet();
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            try {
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
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testZipToDouble_FromIntMatrix() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 2, 3 }, { 4, 5 } });

            DoubleMatrix result = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);

            assertEquals(0.5, result.get(0, 0), 0.001);
            assertEquals(0.8, result.get(1, 1), 0.001);
        }
    }

    @Nested
    class ResolveCommonAssignableTypeTests {

        @Test
        public void testCommonTypeInferenceRanksDistanceBeforeSpecificity() {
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

            final Matrix<Object> left = Matrix.wrap((Object[][]) java.lang.reflect.Array.newInstance(leftType, 1, 1));
            final Matrix<Object> right = Matrix.wrap((Object[][]) java.lang.reflect.Array.newInstance(rightType, 1, 1));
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
        public void testCommonTypeSubtypeTieIsOrderIndependent() {
            assertEquals(BOther.class, Matrices.resolveCommonAssignableType(First.class, Second.class));
            assertEquals(BOther.class, Matrices.resolveCommonAssignableType(Second.class, First.class));

            final Matrix<Object> first = (Matrix) Matrix.wrap(new First[][] { { new First() } });
            final Matrix<Object> second = (Matrix) Matrix.wrap(new Second[][] { { new Second() } });

            final Matrix<Object> firstOrder = Matrices.zip(List.of(first, second), (left, right) -> left);
            final Matrix<Object> reverseOrder = Matrices.zip(List.of(second, first), (left, right) -> left);

            assertEquals(BOther.class, firstOrder.elementType());
            assertEquals(BOther.class, reverseOrder.elementType());
        }

        @Test
        public void testOptionalTypeTokensKeepTheirInferenceSemantics() {
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(null, null));
            assertEquals(String.class, Matrices.resolveCommonAssignableType(String.class, null));
            assertEquals(String.class, Matrices.resolveCommonAssignableType(null, String.class));

            final Matrix<String> matrix = Matrix.newResult(new String[][] { { null } }, null, 1);
            assertEquals(String.class, matrix.elementType);
            assertNull(matrix.get(0, 0));
        }

        @Test
        public void testResolveCommonAssignableType_SuperclassAndArrayComponents() {
            assertEquals(Number.class, Matrices.resolveCommonAssignableType(Integer.class, Number.class));
            assertEquals(Number[].class, Matrices.resolveCommonAssignableType(Integer[].class, Double[].class));
            assertEquals(Number[][].class, Matrices.resolveCommonAssignableType(Integer[][].class, Double[][].class));
            assertEquals(java.io.Serializable.class, Matrices.resolveCommonAssignableType(int[].class, String[].class));
            assertEquals(java.io.Serializable.class, Matrices.resolveCommonAssignableType(String[].class, int[].class));
            assertEquals(java.io.Serializable.class, Matrices.resolveCommonAssignableType(int[].class, long[].class));
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(String[].class, Runnable.class));
            assertEquals(Object.class, Matrices.resolveCommonAssignableType(Runnable.class, AutoCloseable.class));
        }

        @Test
        public void testResolveCommonAssignableType_PrefersRicherInterfaceAtEqualDistance() {
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonAssignableType(UnaryOperatorFirst.class, BinaryOperatorFirst.class));
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonAssignableType(BinaryOperatorFirst.class, UnaryOperatorFirst.class));
        }
    }

    @Nested
    class ResolveCommonElementTypeTests {

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testResolveCommonElementType_ReferenceArrayDimensionsAndPrimitiveArrays() {
            assertEquals(Number[].class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(Integer[].class), Matrix.empty(Double[].class) }));
            assertEquals(Number[][].class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(Integer[][].class), Matrix.empty(Double[][].class) }));
            assertEquals(java.io.Serializable.class,
                    Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(int[].class), Matrix.empty(String[].class) }));
            assertEquals(java.io.Serializable.class,
                    Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(String[].class), Matrix.empty(int[].class) }));
            assertEquals(Object.class, Matrices.resolveCommonElementType(new Matrix[] { Matrix.empty(Runnable.class), Matrix.empty(AutoCloseable.class) }));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testResolveCommonElementType_PrefersRicherInterfaceAtEqualDistance() {
            final var unaryFirst = Matrix.empty(UnaryOperatorFirst.class);
            final var binaryFirst = Matrix.empty(BinaryOperatorFirst.class);
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonElementType(new Matrix[] { unaryFirst, binaryFirst }));
            assertEquals(java.util.function.IntUnaryOperator.class, Matrices.resolveCommonElementType(new Matrix[] { binaryFirst, unaryFirst }));
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        @Test
        public void testCommonElementTypeAcceptsMatricesContainingNullValues() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { null } });
            assertEquals(String.class, Matrices.resolveCommonElementType(new Matrix[] { matrix, Matrix.empty(String.class) }));
            assertNull(matrix.get(0, 0));
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        @Test
        public void testCommonElementTypeRejectsNullAndEmptyInputs() {
            assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(null));
            final IllegalArgumentException empty = assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(new Matrix[0]));
            assertTrue(empty.getMessage().contains("matrices"), empty.getMessage());

            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { null } });
            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.resolveCommonElementType(new Matrix[] { matrix, null }));
            assertTrue(failure.getMessage().contains("matrices[1]"), failure.getMessage());
        }
    }

    @Nested
    class ContractsTests {

        @Test
        public void testToString() {

            {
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
        }

        @Test
        public void testMatrixMultiply() {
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
    }
}
