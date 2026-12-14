package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CharMatrixVectorAndCopyTest extends MatrixTestSupport {

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void unsignedScalarProductsNarrowOnlyAfterAccumulatingTheEntireDotProduct(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final Random random = new Random(729);

        for (final int width : new int[] { 1, 2, 2048, 2049, 8193 }) {
            final char[] row = new char[width];
            final char[][] column = new char[width][1];
            final CharMatrix left = CharMatrix.wrap(row);
            final CharMatrix right = CharMatrix.wrap(column);

            long expected = 0;
            for (int k = width / 3; k < width; k++) {
                row[k] = k == width - 1 ? Character.MAX_VALUE : (char) random.nextInt();
                column[k][0] = k == width - 1 ? Character.MAX_VALUE : (char) random.nextInt();
                expected += (long) row[k] * column[k][0];
            }

            assertEquals((char) expected, left.matrixMultiply(right).get(0, 0));
            assertEquals(expected, left.matrixMultiplyWidened(right).get(0, 0));
            final ArithmeticException overflow = assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
            assertEquals("char overflow: " + expected, overflow.getMessage());
        }
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void exactVectorsHandleZeroRowsAndOverflowInLaterRows(final ParallelMode mode) {
        Matrices.setParallelMode(mode);

        for (final int width : new int[] { 2, 2048, 2049 }) {
            final char[][] column = new char[width][1];
            column[0][0] = Character.MAX_VALUE;
            column[width - 1][0] = 1;
            final CharMatrix right = CharMatrix.wrap(column);

            for (final int rows : new int[] { 1, 2, 5 }) {
                final CharMatrix left = CharMatrix.empty().resize(rows, width);
                left.set(rows - 1, 0, (char) 1);
                assertEquals(left.matrixMultiply(right), left.matrixMultiplyExact(right));

                left.set(rows - 1, width - 1, (char) 1);
                final ArithmeticException failure = assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
                assertEquals("char overflow: 65536", failure.getMessage());
            }
        }
    }

    @Test
    void wideRepetitionsKeepZeroRunsBetweenNonzeroValuesAndOwnEveryRow() {
        final char[] row = { 0, 'A', 0, 0, Character.MAX_VALUE, 0 };

        for (final int repeat : new int[] { 8, 9, 67 }) {
            final CharMatrix result = CharMatrix.wrap(row).repeatElements(2, repeat);
            assertNotSame(result.rowView(0), result.rowView(1));

            for (int j = 0; j < row.length * repeat; j++) {
                assertEquals(row[j / repeat], result.get(0, j));
                assertEquals(row[j / repeat], result.get(1, j));
            }
        }
    }

    @Test
    void copyingZeroColumnsPreservesEveryDistinctRow() {
        final CharMatrix input = CharMatrix.empty().resize(4, 0);
        final CharMatrix sliced = CharMatrix.empty().resize(4, 5).copyRegion(0, 4, 2, 2);
        final CharMatrix pair = input.copyRows(1, 3);

        for (final CharMatrix result : List.of(input.copyRows(0, 4), sliced, input.flipVertically(), pair.stackVertically(pair))) {
            assertEquals(4, result.rowCount());
            assertEquals(0, result.columnCount());
            for (int i = 0; i < result.rowCount(); i++) {
                assertNotSame(input.rowView(i), result.rowView(i));
                for (int j = 0; j < i; j++) {
                    assertNotSame(result.rowView(i), result.rowView(j));
                }
            }
        }
    }
}
