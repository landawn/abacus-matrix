package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.random.RandomGenerator;

import org.junit.jupiter.api.Test;

class PrimitiveRandomGenerationTest extends MatrixTestSupport {
    @FunctionalInterface
    private interface Factory {
        AbstractMatrix<?, ?, ?, ?, ?> generate(int rows, int columns, RandomGenerator source);
    }

    private static final List<Factory> FACTORIES = List.of(BooleanMatrix::random, ByteMatrix::random, CharMatrix::random, ShortMatrix::random,
            IntMatrix::random, LongMatrix::random, FloatMatrix::random, DoubleMatrix::random);

    @Test
    void consecutiveRowsMatchSeparateCallsOnTheSameGenerator() {
        for (final Factory factory : FACTORIES) {
            final Random rows = new Random(529L);
            final Random cells = new Random(529L);
            final AbstractMatrix<?, ?, ?, ?, ?> matrix = factory.generate(5, 11, rows);

            for (int i = 0; i < matrix.rowCount(); i++) {
                final AbstractMatrix<?, ?, ?, ?, ?> single = factory.generate(1, 11, cells);
                assertTrue(Objects.deepEquals(single.rowView(0), matrix.rowView(i)), matrix.getClass().getSimpleName());
            }

            assertEquals(cells.nextLong(), rows.nextLong(), "Generators must advance by the same amount");
        }
    }

    @Test
    void emptyShapesDoNotDrawAndEmptyRowsAreIndependent() {
        final RandomGenerator source = () -> {
            throw new AssertionError("Unexpected random draw");
        };

        for (final Factory factory : FACTORIES) {
            assertEquals(Integer.MAX_VALUE, factory.generate(0, Integer.MAX_VALUE, source).columnCount());
            final AbstractMatrix<?, ?, ?, ?, ?> matrix = factory.generate(3, 0, source);
            assertEquals(3, matrix.rowCount());
            assertEquals(0, matrix.columnCount());
            assertNotSame(matrix.rowView(0), matrix.rowView(1));
            assertNotSame(matrix.rowView(1), matrix.rowView(2));
        }
    }

    @Test
    void firstDrawFailurePropagatesBeforeAllocatingLaterRows() {
        final IllegalStateException failure = new IllegalStateException("draw failed");
        final RandomGenerator source = () -> {
            throw failure;
        };

        for (final Factory factory : FACTORIES) {
            final Runnable generate = () -> assertSame(failure, assertThrows(IllegalStateException.class, () -> factory.generate(1024, 1024, source)));
            generate.run();

            if (ManagementFactory.getThreadMXBean() instanceof final com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long before = bean.getCurrentThreadAllocatedBytes();
                generate.run();
                final long allocated = bean.getCurrentThreadAllocatedBytes() - before;

                // The row table and first draw need only a few KiB. A full result takes at least one MiB.
                assertTrue(allocated < 256 * 1024, () -> "Allocated " + allocated + " bytes before the first failed draw");
            }
        }
    }
}
