package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Random;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31 tests for {@link BooleanMatrix}: the documented random-source consumption contract of the seeded
 * factories, the multi-line rendering (aligned with the sibling classes), and the parallel paths of {@code unbox},
 * {@code countTrue}, {@code allTrue} and {@code anyTrue} under {@link ParallelMode#AUTO} and
 * {@link ParallelMode#FORCE_ON}.
 */
class BooleanMatrixReviewPass31Test extends MatrixTestSupport {

    /** The documented AUTO threshold of countTrue/allTrue/anyTrue: 64 x Matrices.MIN_COUNT_FOR_PARALLEL cells. */
    private static final int SCAN_PARALLEL_THRESHOLD = 64 * Matrices.MIN_COUNT_FOR_PARALLEL;

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        return Matrices.callWithParallelMode(mode, supplier::get);
    }

    /** Counts nextBoolean() calls and fails on any other draw, so the consumption contract is observable. */
    private static final class CountingGenerator implements RandomGenerator {
        private final Random delegate;
        int nextBooleanCalls;

        CountingGenerator(final long seed) {
            delegate = new Random(seed);
        }

        @Override
        public boolean nextBoolean() {
            nextBooleanCalls++;
            return delegate.nextBoolean();
        }

        @Override
        public long nextLong() {
            throw new AssertionError("only nextBoolean() is documented to be used");
        }
    }

    /** A generator that must never be invoked. */
    private static final RandomGenerator UNUSABLE_GENERATOR = () -> {
        throw new AssertionError("the generator must not be invoked for a matrix without cells");
    };

    // ---- random(int, int, RandomGenerator) / randomRow(int, RandomGenerator): documented consumption contract ----

    @Test
    void seededRandomDrawsOneNextBooleanPerCellInRowMajorOrder() {
        final int rows = 7;
        final int cols = 13;
        final CountingGenerator generator = new CountingGenerator(42L);
        final BooleanMatrix m = BooleanMatrix.random(rows, cols, generator);

        assertEquals(rows * cols, generator.nextBooleanCalls);

        final Random expected = new Random(42L);

        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                assertEquals(expected.nextBoolean(), m.get(i, j), "cell (" + i + ", " + j + ")");
            }
        }
    }

    @Test
    void seededRandomRowDrawsOneNextBooleanPerCellLeftToRight() {
        final CountingGenerator generator = new CountingGenerator(7L);
        final BooleanMatrix m = BooleanMatrix.randomRow(70, generator);

        assertEquals(70, generator.nextBooleanCalls);

        final Random expected = new Random(7L);

        for (int j = 0; j < 70; j++) {
            assertEquals(expected.nextBoolean(), m.get(0, j), "column " + j);
        }
    }

    @Test
    void seededRandomDoesNotInvokeTheGeneratorWithoutCells() {
        assertSame(BooleanMatrix.empty(), BooleanMatrix.random(0, 0, UNUSABLE_GENERATOR));

        final BooleanMatrix zeroRows = BooleanMatrix.random(0, 5, UNUSABLE_GENERATOR);
        assertEquals(0, zeroRows.rowCount());
        assertEquals(5, zeroRows.columnCount());

        final BooleanMatrix zeroColumns = BooleanMatrix.random(4, 0, UNUSABLE_GENERATOR);
        assertEquals(4, zeroColumns.rowCount());
        assertEquals(0, zeroColumns.columnCount());

        final BooleanMatrix emptyRow = BooleanMatrix.randomRow(0, UNUSABLE_GENERATOR);
        assertEquals(1, emptyRow.rowCount());
        assertEquals(0, emptyRow.columnCount());
    }

    // ---- toMultilineString(): rendering is identical to appendTo for every shape ----

    @Test
    void multilineRenderingMatchesAppendToForEveryShape() {
        final Random rnd = new Random(31L);
        final int[][] shapes = { { 0, 0 }, { 0, 4 }, { 3, 0 }, { 1, 1 }, { 1, 5 }, { 5, 1 }, { 3, 4 }, { 17, 9 } };

        for (final int[] shape : shapes) {
            final BooleanMatrix m = shape[0] == 0 ? BooleanMatrix.random(0, shape[1]) : BooleanMatrix.random(shape[0], shape[1], rnd);
            final String rendered = m.toMultilineString();

            final StringBuilder sb = new StringBuilder();
            m.appendTo(sb);
            assertEquals(sb.toString(), rendered, shape[0] + " x " + shape[1] + " (StringBuilder)");

            // A non-StringBuilder Appendable takes the generic rendering path.
            final StringBuilder viaAppendable = new StringBuilder();
            m.appendTo(new Appendable() {
                @Override
                public Appendable append(final CharSequence csq) {
                    viaAppendable.append(csq);
                    return this;
                }

                @Override
                public Appendable append(final CharSequence csq, final int start, final int end) {
                    viaAppendable.append(csq, start, end);
                    return this;
                }

                @Override
                public Appendable append(final char c) throws IOException {
                    viaAppendable.append(c);
                    return this;
                }
            });
            assertEquals(viaAppendable.toString(), rendered, shape[0] + " x " + shape[1] + " (Appendable)");
        }

        assertEquals("[]", BooleanMatrix.empty().toMultilineString());
        assertEquals("[]", BooleanMatrix.random(0, 3).toMultilineString());
        assertEquals("[]\n[]\n[]", BooleanMatrix.wrap(new boolean[3][0]).toMultilineString());
        assertEquals("[true, false]\n[false, true]", BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }).toMultilineString());
    }

    // ---- unbox(Matrix): documented to run in parallel for large inputs ----

    @Test
    void unboxGivesTheSameResultInEveryParallelMode() {
        final int rows = 300;
        final int cols = 301;
        final Random rnd = new Random(5L);
        final Boolean[][] cells = new Boolean[rows][cols];

        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                final int pick = rnd.nextInt(3);
                cells[i][j] = pick == 0 ? null : pick == 1;
            }
        }

        final Matrix<Boolean> boxed = Matrix.wrap(Boolean.class, cells);
        final BooleanMatrix sequential = under(ParallelMode.FORCE_OFF, () -> BooleanMatrix.unbox(boxed));

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.AUTO, ParallelMode.FORCE_ON }) {
            assertEquals(sequential, under(mode, () -> BooleanMatrix.unbox(boxed)), mode.name());
        }

        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                assertEquals(Boolean.TRUE.equals(cells[i][j]), sequential.get(i, j));
            }
        }
    }

    // ---- countTrue/allTrue/anyTrue: same answers on both sides of the documented AUTO threshold ----

    @Test
    void scanReductionsAgreeAcrossModesAroundTheAutoThreshold() {
        final int[][] shapes = { { 1, SCAN_PARALLEL_THRESHOLD - 1 }, { 1, SCAN_PARALLEL_THRESHOLD }, { 725, 725 }, { SCAN_PARALLEL_THRESHOLD + 3, 1 } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int cols = shape[1];
            final String tag = rows + " x " + cols;

            final BooleanMatrix allTrue = BooleanMatrix.wrap(new boolean[rows][cols]);
            allTrue.fill(true);
            final BooleanMatrix allFalse = BooleanMatrix.wrap(new boolean[rows][cols]);

            // A single differing cell in the last position must be found by every block split.
            final BooleanMatrix oneFalse = allTrue.copy();
            oneFalse.set(rows - 1, cols - 1, false);
            final BooleanMatrix oneTrue = allFalse.copy();
            oneTrue.set(rows - 1, cols - 1, true);

            final long cells = (long) rows * cols;

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.AUTO, ParallelMode.FORCE_ON }) {
                final String label = tag + " " + mode;

                assertEquals(cells, (long) under(mode, allTrue::countTrue), label);
                assertEquals(0L, (long) under(mode, allFalse::countTrue), label);
                assertEquals(cells - 1, (long) under(mode, oneFalse::countTrue), label);
                assertEquals(1L, (long) under(mode, oneTrue::countTrue), label);
                assertEquals(1L, (long) under(mode, oneFalse::countFalse), label);

                assertTrue(under(mode, allTrue::allTrue), label);
                assertFalse(under(mode, oneFalse::allTrue), label);
                assertFalse(under(mode, allFalse::anyTrue), label);
                assertTrue(under(mode, oneTrue::anyTrue), label);
                assertTrue(under(mode, allFalse::noneTrue), label);
                assertFalse(under(mode, oneTrue::noneTrue), label);
            }
        }
    }

    @Test
    void scanReductionsHandleEmptyShapesInEveryMode() {
        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.AUTO, ParallelMode.FORCE_ON }) {
            for (final BooleanMatrix m : new BooleanMatrix[] { BooleanMatrix.empty(), BooleanMatrix.random(0, 4), BooleanMatrix.wrap(new boolean[4][0]) }) {
                final String label = m.rowCount() + " x " + m.columnCount() + " " + mode;

                assertEquals(0L, (long) under(mode, m::countTrue), label);
                assertEquals(0L, (long) under(mode, m::countFalse), label);
                assertTrue(under(mode, m::allTrue), label);
                assertFalse(under(mode, m::anyTrue), label);
                assertTrue(under(mode, m::noneTrue), label);
            }
        }
    }
}
