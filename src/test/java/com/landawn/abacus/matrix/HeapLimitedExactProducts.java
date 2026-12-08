package com.landawn.abacus.matrix;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * Runs exact matrix products that overflow, each sequentially and then in parallel, and prints how each one ended.
 * {@code ExactProductAndRenderingFixesTest} runs it in a child JVM with a small heap and a fixed processor count: the
 * products are sized so that the sequential path reports its overflow in that heap, and a parallel path whose memory
 * grew with the processor count ran out of memory instead: scratch as wide as a result row per running task, a result
 * row per running task allocated once its first part fitted, or rows in progress bounded by a task count. A product
 * that overflows only in its last column keeps the workers on its rows for as long as possible before the overflow is
 * found.
 *
 * <p>The arguments are the indexes of the {@link #CASES} to run, all of them if there are none. Each line of output
 * reads {@code <case> under <mode>: <outcome>}, the outcome being the exception's {@code toString()}, or
 * {@code "no exception"}.</p>
 */
public final class HeapLimitedExactProducts {

    /** Each case's label and the message its overflow reports, in the order {@link #main(String[])} runs them. */
    static final String[][] CASES = { { "int, int overflow in every cell", "integer overflow" }, //
            { "int, int overflow in the last column", "integer overflow" }, //
            { "int fitting in long, int overflow in the last column", "integer overflow" }, //
            { "int widened, long overflow in the last column", "long overflow" }, //
            { "long, long overflow in the last column", "long overflow" }, //
            { "char, char overflow in the last column", "char overflow" }, //
            { "int, narrow result, int overflow in every cell", "integer overflow" } };

    private static final int ROWS = 64;

    private HeapLimitedExactProducts() {
    }

    /** Builds {@code ROWS} left-hand rows {@code [first, second]}. */
    private static int[][] intLeft(final int first, final int second) {
        final int[][] rows = new int[ROWS][];

        for (int i = 0; i < ROWS; i++) {
            rows[i] = new int[] { first, second };
        }

        return rows;
    }

    /** Builds two right-hand rows whose columns are all {@code [first, second]}, or only the last one if {@code lastOnly}. */
    private static int[][] intRight(final int columns, final int first, final int second, final boolean lastOnly) {
        final int[][] rows = new int[2][columns];
        final int from = lastOnly ? columns - 1 : 0;
        Arrays.fill(rows[0], from, columns, first);
        Arrays.fill(rows[1], from, columns, second);
        return rows;
    }

    private static Supplier<Object> product(final int caseIndex) {
        final int min = Integer.MIN_VALUE;

        switch (caseIndex) {
            case 0: {
                // Every cell is 2^62: it fits in a long but not in an int, so every dot product is finished to rule out
                // a long overflow, which would be reported first.
                final IntMatrix left = IntMatrix.wrap(intLeft(min, 0));
                final IntMatrix right = IntMatrix.wrap(intRight(1_800_000, min, 0, false));
                return () -> left.matrixMultiplyExact(right);
            }

            case 1: {
                final IntMatrix left = IntMatrix.wrap(intLeft(min, 0));
                final IntMatrix right = IntMatrix.wrap(intRight(1_800_000, min, 0, true));
                return () -> left.matrixMultiplyExact(right);
            }

            case 2: {
                // Products of at most 2^40 cannot overflow a long, so this takes the carry-free kernel; cells are 2^41.
                final IntMatrix left = IntMatrix.wrap(intLeft(1 << 20, 1 << 20));
                final IntMatrix right = IntMatrix.wrap(intRight(1_800_000, 1 << 20, 1 << 20, true));
                return () -> left.matrixMultiplyExact(right);
            }

            case 3: {
                // Cells of 2^63: one past Long.MAX_VALUE.
                final IntMatrix left = IntMatrix.wrap(intLeft(min, min));
                final IntMatrix right = IntMatrix.wrap(intRight(1_800_000, min, min, true));
                return () -> left.matrixMultiplyWidenedExact(right);
            }

            case 4: {
                final int columns = 1_000_000;
                final long[][] leftRows = new long[ROWS][];

                for (int i = 0; i < ROWS; i++) {
                    leftRows[i] = new long[] { Long.MAX_VALUE, 0 };
                }

                final long[][] rightRows = new long[2][columns];
                rightRows[0][columns - 1] = 2L;
                final LongMatrix left = LongMatrix.wrap(leftRows);
                final LongMatrix right = LongMatrix.wrap(rightRows);
                return () -> left.matrixMultiplyExact(right);
            }

            case 5: {
                final int columns = 3_000_000;
                final char[][] leftRows = new char[ROWS][];

                for (int i = 0; i < ROWS; i++) {
                    leftRows[i] = new char[] { 300, 0 };
                }

                final char[][] rightRows = new char[2][columns];
                rightRows[0][columns - 1] = (char) 300;
                final CharMatrix left = CharMatrix.wrap(leftRows);
                final CharMatrix right = CharMatrix.wrap(rightRows);
                return () -> left.matrixMultiplyExact(right);
            }

            default: {
                // Rows narrower than one band of a wide product, many of them: 2^62 in every cell, as in case 0.
                final int[][] leftRows = new int[2048][];

                for (int i = 0; i < leftRows.length; i++) {
                    leftRows[i] = new int[] { min, 0 };
                }

                final IntMatrix left = IntMatrix.wrap(leftRows);
                final IntMatrix right = IntMatrix.wrap(intRight(16_000, min, 0, false));
                return () -> left.matrixMultiplyExact(right);
            }
        }
    }

    /**
     * Runs the given cases, each under {@link ParallelMode#FORCE_OFF} and then {@link ParallelMode#FORCE_ON}.
     *
     * @param args the indexes of the cases to run; all of them if empty
     */
    public static void main(final String[] args) {
        final int[] caseIndexes = args.length == 0 ? java.util.stream.IntStream.range(0, CASES.length).toArray()
                : Arrays.stream(args).mapToInt(Integer::parseInt).toArray();

        for (final int c : caseIndexes) {
            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                String outcome;

                try {
                    // Built afresh each time, so nothing from the previous run stays reachable.
                    final Supplier<Object> product = product(c);
                    Matrices.runWithParallelMode(mode, () -> {
                        product.get();
                    });
                    outcome = "no exception";
                } catch (final Throwable e) {
                    outcome = e.toString();
                }

                System.out.println(CASES[c][0] + " under " + mode + ": " + outcome);
            }
        }
    }
}
