package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

class MatrixSnapshotAndOutputTest extends MatrixTestSupport {

    @Test
    void sparseLateReadsNeedOnlyOneOuterCopyAndOnePrefix() {
        final int height = 65_536;
        final int[][] rows = new int[height][3];
        final IntMatrix matrix = IntMatrix.wrap(rows);
        final int[][] source = new int[height][];
        Arrays.fill(source, new int[] { 7 });
        rows[0][1] = 42;
        source[height - 2] = source[height - 1] = rows[0];

        final int[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 0, 1);
        assertSame(source[0], snapshot[0]);
        assertSame(snapshot[height - 2], snapshot[height - 1]);
        assertArrayEquals(new int[] { 0, 42 }, snapshot[height - 1]);

        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                && bean.isThreadAllocatedMemoryEnabled()) {
            final long before = bean.getCurrentThreadAllocatedBytes();
            final int[][] repeated = matrix.snapshotRowsIfBackingRows(source, 0, 1);
            final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
            // Allow 8 bytes per outer reference plus room for the two-entry index and the prefix.
            assertTrue(allocated < 8L * height + 32_768, "Allocated " + allocated + " bytes");
            assertSame(repeated[height - 2], repeated[height - 1]);
        }

        matrix.copyFrom(0, 1, source);
        assertEquals(7, rows[0][1]);
        assertEquals(42, rows[height - 2][2]);
        assertEquals(42, rows[height - 1][2]);
    }

    @Test
    void onlyReadsAfterTheWriteUseTheSavedPrefix() {
        for (final int count : new int[] { 7, 16, 17, 18, 128 }) {
            final Integer[][] rows = new Integer[count + 1][3];
            final Integer[] repeated = rows[4];
            repeated[0] = 42;
            repeated[1] = 43;
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, rows);
            final Integer[][] source = new Integer[count][];
            Arrays.fill(source, repeated);
            source[0] = new Integer[] { 10 };
            source[1] = rows[1];

            final Integer[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 1, 1);
            assertSame(repeated, snapshot[2]);
            assertSame(repeated, snapshot[3]); // The aligned write starts after its own read.
            assertNotSame(repeated, snapshot[4]);
            assertArrayEquals(new Integer[] { 42, 43 }, snapshot[4]);
            for (int i = 5; i < count; i++) {
                assertSame(snapshot[4], snapshot[i]);
            }

            matrix.copyFrom(1, 1, source);
            for (int i = 3; i < rows.length; i++) {
                assertEquals(42, rows[i][1]);
                assertEquals(43, rows[i][2]);
            }
        }
    }

    @Test
    void mixedAliasedRowsMatchAnIndependentCopyAcrossBothIndexStrategies() {
        final Random random = new Random(971);
        for (final int height : new int[] { 2, 15, 16, 17, 18, 50, 100 }) {
            for (int trial = 0; trial < 50; trial++) {
                final int[][] rows = new int[height][7];
                for (int i = 0; i < rows.length; i++) {
                    for (int j = 0; j < rows[i].length; j++) {
                        rows[i][j] = 10 * i + j;
                    }
                }
                final IntMatrix matrix = IntMatrix.wrap(rows);
                final IntMatrix expected = matrix.copy();
                final int destRow = random.nextInt(height / 2 + 1);
                final int destColumn = random.nextInt(5);
                final int[][] source = new int[height][];
                for (int i = 0; i < source.length; i++) {
                    source[i] = switch (random.nextInt(8)) {
                        case 0 -> null;
                        case 1 -> new int[0];
                        case 2 -> new int[] { -1, -2 };
                        case 3 -> rows[(destRow + i) % height];
                        case 4 -> rows[destRow];
                        default -> rows[random.nextInt(height)];
                    };
                }

                expected.copyFrom(destRow, destColumn, source);
                matrix.copyFrom(destRow, destColumn, source);
                assertEquals(expected, matrix, "height=" + height + ", trial=" + trial);
            }
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_OUT)
    void printingLargePrimitiveMatricesPreservesSeparatorsAndFailureBehavior() {
        final CharMatrix matrix = CharMatrix.wrap(new char[3][4000]);
        matrix.set(1, 0, '\n');
        matrix.set(2, 3999, '\u03c0');
        final String expected = matrix.toMultilineString() + System.lineSeparator();
        final PrintStream original = System.out;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream output = new PrintStream(bytes, false, StandardCharsets.UTF_8)) {
            System.setOut(output);
            matrix.println();
            final Object bad = new Object() {
                @Override
                public String toString() {
                    throw new IllegalStateException();
                }
            };
            final Matrix<Object> objects = Matrix.wrap(Object.class, new Object[][] { { "before", bad } });
            assertThrows(IllegalStateException.class, objects::println);
        } finally {
            System.setOut(original);
        }
        assertEquals(expected, bytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    @ResourceLock(Resources.SYSTEM_OUT)
    void anotherPrintlnCannotSplitAChunkedMatrixOrItsFinalNewline() throws InterruptedException {
        final IntMatrix matrix = IntMatrix.wrap(new int[1][100_000]);
        final String expected = matrix.toMultilineString() + System.lineSeparator() + "marker" + System.lineSeparator();
        final CountDownLatch firstWrite = new CountDownLatch(1);
        final CountDownLatch printing = new CountDownLatch(1);
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream() {
            @Override
            public void write(final byte[] b, final int off, final int len) {
                super.write(b, off, len);
                if (firstWrite.getCount() != 0) {
                    // Start the competing println while the first chunk still owns the stream lock.
                    firstWrite.countDown();
                    try {
                        assertTrue(printing.await(10, TimeUnit.SECONDS));
                    } catch (final InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
            }
        };
        final PrintStream original = System.out;
        try (PrintStream output = new PrintStream(bytes, false, StandardCharsets.UTF_8)) {
            System.setOut(output);
            final Thread other = Thread.ofPlatform().daemon().start(() -> {
                try {
                    if (firstWrite.await(10, TimeUnit.SECONDS)) {
                        printing.countDown();
                        output.println("marker");
                    }
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            matrix.println();
            other.join();
        } finally {
            System.setOut(original);
        }
        assertEquals(expected, bytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    @ResourceLock(Resources.SYSTEM_OUT)
    void printStreamSubclassReceivesTheWholeRendering() {
        final IntMatrix matrix = IntMatrix.wrap(new int[2][4096]);
        final PrintStream original = System.out;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream output = new PrintStream(bytes, false, StandardCharsets.UTF_8) {
            @Override
            public void println(final String text) {
                super.println("captured " + text);
            }
        }) {
            System.setOut(output);
            matrix.println();
        } finally {
            System.setOut(original);
        }
        assertEquals("captured " + matrix.toMultilineString() + System.lineSeparator(), bytes.toString(StandardCharsets.UTF_8));
    }
}
