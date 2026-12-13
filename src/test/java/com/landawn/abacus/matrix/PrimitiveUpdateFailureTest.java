package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;

import org.junit.jupiter.api.Test;

class PrimitiveUpdateFailureTest extends MatrixTestSupport {

    @Test
    void rectangularDiagonalUpdatesStopAtTheFailingCellEvenWithParallelModeEnabled() {
        Matrices.setParallelMode(ParallelMode.FORCE_ON);
        final IOException failure = new IOException("second diagonal cell");
        final CharMatrix letters = CharMatrix.range('a', 'm').reshape(3, 4);
        assertSame(failure, assertThrows(IOException.class, () -> letters.updateAntiDiagonal(value -> {
            if (value == 'g') {
                throw failure;
            }
            return Character.toUpperCase(value);
        })));
        assertEquals(CharMatrix.wrap(new char[][] { "abcD".toCharArray(), "efgh".toCharArray(), "ijkl".toCharArray() }), letters);

        final FloatMatrix numbers = FloatMatrix.wrap(new float[][] { { -0.0f, 1, 2 }, { 3, 4, 5 }, { 6, 7, 8 }, { 9, 10, 11 } });
        assertSame(failure, assertThrows(IOException.class, () -> numbers.updateMainDiagonal(value -> {
            if (value == 4) {
                throw failure;
            }
            return -value;
        })));
        assertEquals(FloatMatrix.wrap(new float[][] { { 0.0f, 1, 2 }, { 3, 4, 5 }, { 6, 7, 8 }, { 9, 10, 11 } }), numbers);
    }

    @Test
    void nullCoordinateResultRetainsOnlyCompletedRowMajorUpdates() {
        final BooleanMatrix flags = BooleanMatrix.wrap(new boolean[2][3]);
        assertThrows(NullPointerException.class, () -> flags.updateAll((i, j) -> i == 1 && j == 1 ? null : Boolean.TRUE));
        assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true, true }, { true, false, false } }), flags);

        final CharMatrix letters = CharMatrix.range('a', 'g').reshape(2, 3);
        assertThrows(NullPointerException.class, () -> letters.updateAll((i, j) -> i == 1 && j == 0 ? null : Character.valueOf('X')));
        assertEquals(CharMatrix.wrap(new char[][] { "XXX".toCharArray(), "def".toCharArray() }), letters);
    }
}
