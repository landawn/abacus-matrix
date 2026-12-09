package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Random;

import org.junit.jupiter.api.Test;

class MatrixEmptyOperationContractTest extends MatrixTestSupport {

    @Test
    void emptyBooleanOperationsKeepTheirShape() {
        final var empty = BooleanMatrix.empty();
        final var tall = empty.resize(2, 0);
        final var wide = empty.resize(0, 2);
        tall.setRow(1, new boolean[0]);
        wide.setColumn(1, new boolean[0]);
        wide.setAntiDiagonal(new boolean[0]);
        wide.replaceIf(value -> fail("predicate on empty matrix"), true);
        tall.fill(true);
        tall.notInPlace();
        assertEquals(empty.resize(2, 0), tall);
        assertEquals(empty.resize(0, 2), wide);
    }

    @Test
    void emptySmallIntegralOperationsKeepTheirShape() {
        final var bytes = ByteMatrix.empty().resize(2, 0);
        bytes.setRow(1, new byte[0]);
        bytes.updateAll((row, column) -> fail("update on empty byte matrix"));
        bytes.replaceIf(value -> fail("value predicate on empty byte matrix"), (byte) 1);
        bytes.replaceIf((row, column) -> fail("index predicate on empty byte matrix"), (byte) 1);
        bytes.fill((byte) 3);
        bytes.forEach(0, 2, 0, 0, value -> fail("visit on empty byte matrix"));
        assertEquals(ByteMatrix.empty().resize(2, 0), bytes);

        final var shorts = ShortMatrix.empty().resize(2, 0);
        shorts.setRow(1, new short[0]);
        shorts.updateAll((row, column) -> fail("update on empty short matrix"));
        shorts.replaceIf(value -> fail("value predicate on empty short matrix"), (short) 1);
        shorts.replaceIf((row, column) -> fail("index predicate on empty short matrix"), (short) 1);
        shorts.fill((short) 3);
        assertEquals(ShortMatrix.empty().resize(2, 0), shorts);

        final var chars = CharMatrix.empty().resize(0, 2);
        final var tallChars = chars.resize(2, 0);
        tallChars.setRow(1, new char[0]);
        chars.updateAll((row, column) -> fail("update on empty char matrix"));
        chars.replaceIf(value -> fail("value predicate on empty char matrix"), 'x');
        chars.replaceIf((row, column) -> fail("index predicate on empty char matrix"), 'x');
        tallChars.fill('x');
        chars.forEach(0, 0, 0, 2, value -> fail("visit on empty char matrix"));
        assertEquals(CharMatrix.empty().resize(2, 0), tallChars);
        assertEquals(CharMatrix.empty().resize(0, 2), chars);
    }

    @Test
    void emptyIntAndLongOperationsKeepTheirShape() {
        final var ints = IntMatrix.empty().resize(2, 0);
        ints.setRow(1, new int[0]);
        ints.replaceIf(value -> fail("predicate on empty int matrix"), 1);
        ints.fill(3);
        ints.flipHorizontallyInPlace();
        assertEquals(IntMatrix.empty().resize(2, 0), ints);

        final var longs = LongMatrix.empty().resize(2, 0);
        longs.setRow(1, new long[0]);
        longs.replaceIf(value -> fail("value predicate on empty long matrix"), 1);
        longs.replaceIf((row, column) -> fail("index predicate on empty long matrix"), 1);
        longs.fill(3);
        longs.forEach(0, 2, 0, 0, value -> fail("visit on empty long matrix"));
        assertEquals(LongMatrix.empty().resize(2, 0), longs);
    }

    @Test
    void emptyFloatingPointAndObjectOperationsKeepTheirShape() {
        final var floats = FloatMatrix.empty().resize(2, 0);
        floats.setRow(1, new float[0]);
        floats.replaceIf(value -> fail("value predicate on empty float matrix"), 1);
        floats.replaceIf((row, column) -> fail("index predicate on empty float matrix"), 1);
        floats.fill(3);
        floats.forEach(0, 2, 0, 0, value -> fail("visit on empty float matrix"));
        assertEquals(FloatMatrix.empty().resize(2, 0), floats);

        final var doubles = DoubleMatrix.empty().resize(2, 0);
        doubles.setRow(1, new double[0]);
        doubles.replaceIf(value -> fail("predicate on empty double matrix"), 1);
        doubles.fill(3);
        doubles.flipHorizontallyInPlace();
        doubles.forEach(0, 2, 0, 0, value -> fail("visit on empty double matrix"));
        assertEquals(DoubleMatrix.empty().resize(2, 0), doubles);

        final var objects = Matrix.empty(String.class).resize(2, 0);
        objects.replaceIf(value -> fail("predicate on empty object matrix"), "new");
        objects.fill("new");
        assertEquals(Matrix.empty(String.class).resize(2, 0), objects);
    }

    @Test
    void randomFactoriesForEmptyShapesConsumeNoRandomValues() {
        final var rng = new Random(42);
        assertEquals(ShortMatrix.empty(), ShortMatrix.random(0, 0));
        assertEquals(ShortMatrix.empty(), ShortMatrix.random(0, 0, rng));
        assertEquals(CharMatrix.empty(), CharMatrix.random(0, 0, rng));
        assertEquals(FloatMatrix.empty(), FloatMatrix.random(0, 0, rng));
        assertEquals(DoubleMatrix.empty(), DoubleMatrix.random(0, 0, rng));
        assertEquals(new Random(42).nextLong(), rng.nextLong());
    }

    @Test
    void emptyNumericConversionsReturnEmptyResultsOfTheRequestedType() {
        assertEquals(FloatMatrix.empty(), ByteMatrix.empty().toFloatMatrix());
        assertEquals(DoubleMatrix.empty(), ByteMatrix.empty().toDoubleMatrix());
        assertEquals(LongMatrix.empty(), CharMatrix.empty().toLongMatrix());
        assertEquals(FloatMatrix.empty(), CharMatrix.empty().toFloatMatrix());
        assertEquals(DoubleMatrix.empty(), CharMatrix.empty().toDoubleMatrix());
        assertEquals(FloatMatrix.empty(), LongMatrix.empty().toFloatMatrix());
        assertEquals(LongMatrix.empty(), FloatMatrix.empty().toLongMatrix());
        assertEquals(LongMatrix.empty(), DoubleMatrix.empty().toLongMatrix());
        assertEquals(FloatMatrix.empty(), DoubleMatrix.empty().toFloatMatrix());
    }
}
