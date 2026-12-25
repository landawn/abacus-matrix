package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class MatricesPerformanceRegressionTest extends MatrixTestSupport {
    @Test
    void sameModeScopesRestoreChangesMadeByTheCallback() {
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
    void singleWindowCoversEveryBandAndReusesNullScratch() {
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
    void firstColumnOfEveryRowRefillsAllZipArguments() {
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

    private interface Common {
    }

    // Sorts before Common, so the name tie-break cannot hide an input left out of the intersection.
    private interface Alpha {
    }

    private interface Left extends Alpha, Common {
    }

    private interface Middle extends Common, Alpha {
    }

    private interface Right extends Common {
    }

    private interface Indirect extends Right {
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void directInterfaceIntersectionIncludesEveryDistinctInputAndFallsBackToInheritedTypes() {
        final Matrix<?> left = Matrix.empty(Left.class);
        final Matrix<?> middle = Matrix.empty(Middle.class);
        final Matrix<?> right = Matrix.empty(Right.class);
        final Matrix<?> indirect = Matrix.empty(Indirect.class);
        assertSame(Common.class, Matrices.resolveCommonElementType(new Matrix[] { left, middle, left, right, middle }));
        assertSame(Common.class, Matrices.resolveCommonElementType(new Matrix[] { right, middle, left, right, indirect }));
        assertSame(Common.class, Matrices.resolveCommonAssignableType(Left.class, Indirect.class));
    }
}
