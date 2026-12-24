package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExactBlockFailureTest extends MatrixTestSupport {
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void overflowStopsSubsequentBlocks(final boolean subtract) {
        // Subtraction fails on the first cell, addition after the row has been allocated.
        final byte[][] bytes = { { Byte.MIN_VALUE, Byte.MAX_VALUE }, { 1, 1 } };
        final byte[][] byteResult = new byte[2][];
        checkFailure(byteResult,
                (i, failed) -> ByteMatrix.addOrSubtractExactBlock(bytes, new byte[][] { { 1, 1 }, { 1, 1 } }, subtract, byteResult, 2, i, i + 1, 0, 2, failed));

        final char[][] chars = { { Character.MIN_VALUE, Character.MAX_VALUE }, { 1, 1 } };
        final char[][] charResult = new char[2][];
        checkFailure(charResult,
                (i, failed) -> CharMatrix.addOrSubtractExactBlock(chars, new char[][] { { 1, 1 }, { 1, 1 } }, subtract, charResult, 2, i, i + 1, 0, 2, failed));

        final short[][] shorts = { { Short.MIN_VALUE, Short.MAX_VALUE }, { 1, 1 } };
        final short[][] shortResult = new short[2][];
        checkFailure(shortResult, (i, failed) -> ShortMatrix.addOrSubtractExactBlock(shorts, new short[][] { { 1, 1 }, { 1, 1 } }, subtract, shortResult, 2, i,
                i + 1, 0, 2, failed));

        final int[][] ints = { { Integer.MIN_VALUE, Integer.MAX_VALUE }, { 1, 1 } };
        final int[][] intResult = new int[2][];
        checkFailure(intResult,
                (i, failed) -> IntMatrix.addOrSubtractExactBlock(ints, new int[][] { { 1, 1 }, { 1, 1 } }, subtract, intResult, 2, i, i + 1, 0, 2, failed));

        final long[][] longs = { { Long.MIN_VALUE, Long.MAX_VALUE }, { 1, 1 } };
        final long[][] longResult = new long[2][];
        checkFailure(longResult,
                (i, failed) -> LongMatrix.addOrSubtractExactBlock(longs, new long[][] { { 1, 1 }, { 1, 1 } }, subtract, longResult, 2, i, i + 1, 0, 2, failed));
    }

    private static void checkFailure(final Object[] result, final BiConsumer<Integer, AtomicBoolean> block) {
        final AtomicBoolean failed = new AtomicBoolean();
        assertThrows(ArithmeticException.class, () -> block.accept(0, failed));
        assertTrue(failed.get(), result.getClass().getTypeName());
        block.accept(1, failed);
        assertNull(result[1]);
    }

    @Test
    void failedCancellationCheckSignalsFailureAndPreservesTheCause() {
        final AtomicBoolean failed = new AtomicBoolean();
        final IllegalStateException cause = new IllegalStateException();
        final int[][] input = { { 1 } };
        final int[][] result = new int[1][];

        assertSame(cause,
                assertThrows(IllegalStateException.class, () -> IntMatrix.addOrSubtractExactBlock(input, input, false, result, 1, 0, 1, 0, 1, failed, () -> {
                    throw cause;
                })));
        assertTrue(failed.get());
        assertNull(result[0]);
    }
}
