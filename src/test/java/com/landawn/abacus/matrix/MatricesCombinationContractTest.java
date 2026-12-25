package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.AbstractCollection;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.Throwables;

class MatricesCombinationContractTest extends MatrixTestSupport {

    private static <T> T unexpected() {
        throw new AssertionError("Callback should not be invoked");
    }

    private static <T> List<T> changingOnSnapshot(final List<T> before, final List<T> after) {
        return new ArrayList<>(before) {
            @Override
            public <A> A[] toArray(final A[] destination) {
                clear();
                addAll(after);
                return super.toArray(destination);
            }
        };
    }

    // The first iteration validates method arguments. Simulate a different collection
    // at the instant toArray takes the snapshot without relying on thread timing.
    private static <T> List<T> snapshotOf(final List<T> visible, final List<T> snapshot) {
        return new AbstractList<>() {
            @Override
            public T get(final int index) {
                return visible.get(index);
            }

            @Override
            public int size() {
                return visible.size();
            }

            @Override
            public <A> A[] toArray(final A[] target) {
                return snapshot.toArray(target);
            }
        };
    }

    private static <T> List<T> nullOnSecondTraversal(final T matrix) {
        return new ArrayList<>(List.of(matrix)) {
            private int accesses;

            @Override
            public Iterator<T> iterator() {
                if (++accesses == 2) {
                    set(0, null);
                }
                return super.iterator();
            }

            @Override
            public <A> A[] toArray(final A[] a) {
                if (++accesses == 2) {
                    set(0, null);
                }
                return super.toArray(a);
            }
        };
    }

    @Nested
    class ZipOperations {

        @ParameterizedTest
        @ValueSource(booleans = { false, true })
        void sequentialPrimitiveZipsRespectCallbackArrayOwnership(final boolean share) {
            final var bytes = List.of(ByteMatrix.wrap(new byte[][] { { 2 }, { 4 }, { 6 }, { 8 } }),
                    ByteMatrix.wrap(new byte[][] { { 1 }, { 3 }, { 5 }, { 7 } }));
            final var ints = List.of(bytes.get(0).toIntMatrix(), bytes.get(1).toIntMatrix());
            final var longs = List.of(bytes.get(0).toLongMatrix(), bytes.get(1).toLongMatrix());
            final var doubles = List.of(bytes.get(0).toDoubleMatrix(), bytes.get(1).toDoubleMatrix());
            final var sums = IntMatrix.wrap(new int[][] { { 3 }, { 7 }, { 11 }, { 15 } });
            final var strings = Matrix.wrap(new String[][] { { "[2, 1]" }, { "[4, 3]" }, { "[6, 5]" }, { "[8, 7]" } });

            assertZip(sums, share, capture -> Matrices.zipToInt(bytes, v -> {
                capture.accept(v);
                return v[0] + v[1];
            }, share));
            assertZip(sums.toLongMatrix(), share, capture -> Matrices.zipToLong(ints, v -> {
                capture.accept(v);
                return (long) v[0] + v[1];
            }, share));
            assertZip(sums.toDoubleMatrix(), share, capture -> Matrices.zipToDouble(ints, v -> {
                capture.accept(v);
                return (double) v[0] + v[1];
            }, share));
            assertZip(sums.toDoubleMatrix(), share, capture -> Matrices.zipToDouble(longs, v -> {
                capture.accept(v);
                return (double) v[0] + v[1];
            }, share));
            assertZip(strings, share, capture -> Matrices.zipToObj(bytes, v -> {
                capture.accept(v);
                return Arrays.toString(v);
            }, share, String.class));
            assertZip(strings, share, capture -> Matrices.zipToObj(ints, v -> {
                capture.accept(v);
                return Arrays.toString(v);
            }, share, String.class));
            assertZip(strings, share, capture -> Matrices.zipToObj(longs, v -> {
                capture.accept(v);
                return Arrays.toString(v);
            }, share, String.class));
            assertZip(Matrix.wrap(new String[][] { { "[2.0, 1.0]" }, { "[4.0, 3.0]" }, { "[6.0, 5.0]" }, { "[8.0, 7.0]" } }), share,
                    capture -> Matrices.zipToObj(doubles, v -> {
                        capture.accept(v);
                        return Arrays.toString(v);
                    }, share, String.class));
        }

        private static void assertZip(final Object expected, final boolean share, final Function<Consumer<Object>, ?> zip) {
            final List<Object> captured = new ArrayList<>();
            assertEquals(expected, zip.apply(captured::add));
            assertEquals(4, captured.size());
            final var identities = Collections.newSetFromMap(new IdentityHashMap<>());
            identities.addAll(captured);
            assertEquals(share ? 1 : 4, identities.size());
        }

        @Test
        void emptyPrimitiveZipsNeverInvokeTheCallback() {
            assertEquals(IntMatrix.empty(), Matrices.zipToInt(List.of(ByteMatrix.empty()), v -> fail("empty byte zip")));
            assertEquals(LongMatrix.empty(), Matrices.zipToLong(List.of(IntMatrix.empty()), v -> fail("empty int zip")));
            assertEquals(DoubleMatrix.empty(), Matrices.zipToDouble(List.of(IntMatrix.empty()), v -> fail("empty int zip")));
            assertEquals(DoubleMatrix.empty(), Matrices.zipToDouble(List.of(LongMatrix.empty()), v -> fail("empty long zip")));
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void crossTypeZipsPreserveBothKindsOfEmptyRectangleInEveryMode(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            for (final int[] shape : new int[][] { { 0, 0 }, { 0, Integer.MAX_VALUE }, { 3, 0 } }) {
                final ByteMatrix bytes = ByteMatrix.empty().resize(shape[0], shape[1]);
                final IntMatrix ints = IntMatrix.empty().resize(shape[0], shape[1]);
                final LongMatrix longs = LongMatrix.empty().resize(shape[0], shape[1]);
                for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(Matrices.zipToInt(List.of(bytes, bytes), values -> unexpected(), true),
                        Matrices.zipToLong(List.of(ints, ints), values -> unexpected(), true),
                        Matrices.zipToDouble(List.of(ints, ints), values -> unexpected(), true),
                        Matrices.zipToDouble(List.of(longs, longs), values -> unexpected(), false),
                        Matrices.zipToObj(List.of(ints, ints), values -> unexpected(), true, int[].class))) {
                    assertEquals(shape[0], result.rowCount());
                    assertEquals(shape[1], result.columnCount());
                    if (shape[0] > 0) {
                        assertNotSame(result.rowView(0), result.rowView(1));
                    }
                }
            }
        }

        @Test
        void objectZipCombinesTwoInputsInParallelAndCopiesASingleInput() {
            final var left = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            final var right = Matrix.wrap(new Integer[][] { { 10, 20 }, { 30, 40 } });
            final var combined = Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> Matrices.zip(List.of(left, right), Integer::sum, Integer.class));
            assertEquals(Matrix.wrap(new Integer[][] { { 11, 22 }, { 33, 44 } }), combined);

            final var single = Matrix.wrap(new String[][][] { { { "value" } } });
            final var copy = Matrices.zip(List.of(single), (a, b) -> fail("binary operator for one input"), CharSequence[].class);
            assertEquals(CharSequence[][].class, copy.rowView(0).getClass());
            assertEquals("value", copy.get(0, 0)[0]);
            assertNotSame(single.rowView(0), copy.rowView(0));
        }

        @Test
        void zipChecksAllShapesBeforeTheFirstCallbackAndReportsTheFirstMismatch() {
            final IntMatrix a = IntMatrix.wrap(new int[2][2]);
            final IntMatrix taller = IntMatrix.wrap(new int[3][2]);
            final IntMatrix wider = IntMatrix.wrap(new int[2][3]);
            for (final IntMatrix mismatch : List.of(taller, wider)) {
                final var third = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(a, a, mismatch, (x, y, z) -> unexpected()));
                assertTrue(third.getMessage().contains("third"));
                final var first = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(List.of(a, mismatch, a, wider), (x, y) -> unexpected()));
                assertTrue(first.getMessage().contains("coll[1]"));
            }
        }
    }

    @Nested
    class StackOperations {

        @Test
        void stackRejectsDimensionOverflowEvenWhenThereAreNoCells() {
            final var wide = Matrix.empty(String.class, Integer.MAX_VALUE);
            final var narrow = Matrix.empty(String.class, 1);
            final var horizontal = List.of(wide, narrow);
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(horizontal, String.class)).getMessage()
                    .contains("Merged column count overflow"));
            assertTrue(assertThrows(IllegalArgumentException.class,
                    () -> Matrices.stackHorizontally(changingOnSnapshot(List.of(narrow), horizontal), String.class)).getMessage()
                            .contains("Merged column count overflow"));

            final var tall = Matrix.empty(String.class).resize(1 << 15, 0);
            final var vertical = Collections.nCopies(1 << 16, tall);
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(vertical, String.class)).getMessage()
                    .contains("Merged row count overflow"));
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(changingOnSnapshot(List.of(tall), vertical), String.class))
                    .getMessage()
                    .contains("Merged row count overflow"));
        }

        @Test
        void zeroCellPrimitiveStacksStillCheckTheSumOfTheOtherDimension() {
            final IntMatrix columns = IntMatrix.empty().resize(0, Integer.MAX_VALUE);
            final IntMatrix extra = IntMatrix.empty().resize(0, 1);
            final var wide = assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(columns, extra)));
            assertTrue(wide.getMessage().contains("2147483648"));

            final IntMatrix rows = IntMatrix.wrap(new int[1 << 16][0]);
            final var tall = assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.nCopies(1 << 15, rows)));
            assertTrue(tall.getMessage().contains("2147483648"));
        }

        @Test
        void typedVerticalStackCopiesRowsAlreadyOfTheRequestedType() {
            final var top = Matrix.wrap(new Number[][] { { 1, 2.5 } });
            final var bottom = Matrix.wrap(new Integer[][] { { 3, 4 } });
            final var stacked = Matrices.stackVertically(List.of(top, bottom), Number.class);
            assertEquals(Matrix.wrap(new Number[][] { { 1, 2.5 }, { 3, 4 } }), stacked);
            assertNotSame(top.rowView(0), stacked.rowView(0));
            stacked.set(1, 0, 5.5);
            assertEquals(3, bottom.get(0, 0));
        }

        @Test
        void horizontalStackOfTallMatricesOwnsEveryResultRow() {
            final var column = IntMatrix.empty().resize(9, 1);
            final var other = IntMatrix.empty().resize(9, 2);
            column.set(8, 0, 3);
            other.set(8, 1, 5);
            final var result = Matrices.stackHorizontally(List.of(column, other, column));
            assertEquals(9, result.rowCount());
            assertEquals(4, result.columnCount());
            assertArrayEquals(new int[] { 0, 0, 0, 0 }, result.rowCopy(0));
            assertArrayEquals(new int[] { 3, 0, 5, 3 }, result.rowCopy(8));
            result.set(8, 0, 42);
            assertEquals(3, column.get(8, 0));
            assertEquals(3, result.get(8, 3));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        void typedCollectionStacksValidateInSignatureOrderAndHandleSingleAndDegenerateInputs() {
            final Matrix<Integer> m2x2 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m1x3 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 } });

            // Collection problems: null / empty collection and null elements (reported by index).
            assertEquals("'matrices' cannot be null or empty",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically((Collection<Matrix<Integer>>) null, Number.class))
                            .getMessage());
            assertEquals("'matrices' cannot be null or empty",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(new ArrayList<Matrix<Integer>>(), Number.class))
                            .getMessage());
            assertEquals("matrices[1] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList(m2x2, null), Number.class)).getMessage());
            assertEquals("matrices[1] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(Arrays.asList(m2x2, null), Number.class)).getMessage());

            // Shape mismatch is reported before a null or incompatible target type (signature order: matrices, then type).
            assertEquals("Column count mismatch for stackVertically: matrices[0] has 2 columns but matrices[1] has 3",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(m2x2, m1x3), (Class<Number>) null)).getMessage());
            assertEquals("Column count mismatch for stackVertically: matrices[0] has 2 columns but matrices[1] has 3",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(m2x2, m1x3), (Class) String.class)).getMessage());
            assertEquals("Row count mismatch for stackHorizontally: matrices[0] has 2 rows but matrices[1] has 1",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(m2x2, m1x3), (Class<Number>) null)).getMessage());
            assertEquals("'targetElementType' cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(m2x2), (Class<Number>) null)).getMessage());

            // Matrix.empty() is Object-typed, so a narrower target is rejected exactly like the instance overload.
            final Matrix<Object> empty = Matrix.empty();
            assertEquals("Target element type java.lang.Integer cannot safely store matrices[0]'s runtime element type java.lang.Object",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(empty), (Class) Integer.class)).getMessage());

            // A single input is copied into the exact target type: independent rows, never the input or the shared empty matrix.
            final Matrix<Number> single = Matrices.stackVertically(List.of(m2x2), Number.class);
            assertEquals(Number.class, single.elementType());
            assertEquals(Number[].class, single.unsafeBackingArray()[0].getClass());
            assertNotSame(m2x2.unsafeBackingArray()[0], single.unsafeBackingArray()[0]);
            single.set(0, 0, 0.5d);
            assertEquals(1, m2x2.get(0, 0));

            final Matrix<Object> singleEmpty = Matrices.stackHorizontally(List.of(empty), Object.class);
            assertNotSame(empty, singleEmpty);
            assertEquals(0, singleEmpty.rowCount());
            assertEquals(0, singleEmpty.columnCount());

            // Degenerate shapes keep their non-zero dimension.
            final Matrix<Integer> threeByZero = Matrix.wrap(Integer.class, new Integer[3][0]);
            final Matrix<Number> v6x0 = Matrices.stackVertically(List.of(threeByZero, threeByZero), Number.class);
            assertEquals(6, v6x0.rowCount());
            assertEquals(0, v6x0.columnCount());
            assertEquals(Number.class, v6x0.elementType());
            final Matrix<Number> h3x0 = Matrices.stackHorizontally(List.of(threeByZero, threeByZero), Number.class);
            assertEquals(3, h3x0.rowCount());
            assertEquals(0, h3x0.columnCount());

            final Matrix<Integer> zeroByThree = Matrix.empty(Integer.class, 3);
            final Matrix<Number> v0x3 = Matrices.stackVertically(List.of(zeroByThree, zeroByThree), Number.class);
            assertEquals(0, v0x3.rowCount());
            assertEquals(3, v0x3.columnCount());
            final Matrix<Number> h0x6 = Matrices.stackHorizontally(List.of(zeroByThree, zeroByThree), Number.class);
            assertEquals(0, h0x6.rowCount());
            assertEquals(6, h0x6.columnCount());
        }
    }

    @Nested
    class SnapshotAndCollectionValidation {

        @Test
        void zipRevalidatesTheShapeOfTheSnapshot() {
            final var present = ByteMatrix.wrap(new byte[][] { { 1 } });
            final var wrongShape = ByteMatrix.wrap(new byte[][] { { 1, 2 } });
            for (final var snapshot : List.of(Collections.<ByteMatrix> singletonList(null), Arrays.asList(present, null), List.of(present, wrongShape))) {
                final List<ByteMatrix> changing = changingOnSnapshot(List.of(present), snapshot);
                assertThrows(IllegalArgumentException.class, () -> Matrices.zipToInt(changing, cells -> fail("zip should reject snapshot")));
            }
        }

        @Test
        void changedZipSnapshotIsValidatedBeforeAnyCallbackAndNullTakesPriority() {
            final IntMatrix a = IntMatrix.wrap(new int[2][2]);
            final IntMatrix wrongRows = IntMatrix.wrap(new int[1][2]);
            final IntMatrix wrongColumns = IntMatrix.wrap(new int[2][3]);
            final List<IntMatrix> visible = List.of(a, a);

            for (final IntMatrix mismatch : List.of(wrongRows, wrongColumns)) {
                final var changed = snapshotOf(visible, List.of(a, mismatch));
                final var shape = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(changed, (x, y) -> unexpected()));
                assertTrue(shape.getMessage().contains("coll[1]"));
                final var withNull = snapshotOf(visible, Arrays.asList(a, mismatch, null));
                final var missing = assertThrows(IllegalArgumentException.class, () -> Matrices.zipToLong(withNull, values -> unexpected()));
                assertEquals("coll[2] is null", missing.getMessage());
            }
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(snapshotOf(visible, List.of()), (x, y) -> unexpected()));
        }

        @Test
        void typedStackRevalidatesTheShapeAndElementTypeOfTheSnapshot() {
            final var ints = Matrix.wrap(new Integer[][] { { 1 }, { 2 } });
            for (final var snapshot : List.of(Collections.<Matrix<Integer>> emptyList(), Collections.<Matrix<Integer>> singletonList(null),
                    Arrays.asList(ints, null))) {
                final List<Matrix<Integer>> changing = changingOnSnapshot(List.of(ints), snapshot);
                assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(changing, Integer.class));
            }

            // Simulate a caller using an erased collection type to store a matrix of the wrong element type.
            final var strings = Matrix.wrap(new String[][] { { "a" }, { "b" } });
            @SuppressWarnings({ "rawtypes", "unchecked" })
            final List<Matrix<Integer>> wrongType = (List) List.of(strings);
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(changingOnSnapshot(List.of(ints), wrongType), Integer.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(changingOnSnapshot(List.of(ints), wrongType), Integer::sum, Integer.class));
        }

        @Test
        void changedStackSnapshotKeepsNullAndShapeErrorOrder() {
            final Matrix<String> a = Matrix.wrap(String.class, new String[2][2]);
            final Matrix<String> wider = Matrix.wrap(String.class, new String[2][3]);
            final Matrix<String> taller = Matrix.wrap(String.class, new String[3][2]);
            final List<Matrix<String>> visible = List.of(a, a);

            final var oneWider = snapshotOf(visible, List.of(a, wider));
            final var oneTaller = snapshotOf(visible, List.of(a, taller));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(oneWider, String.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(oneTaller, String.class));
            final var withNull = snapshotOf(visible, Arrays.asList(a, wider, taller, null));
            assertEquals("matrices[3] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(withNull, String.class)).getMessage());
            assertEquals("matrices[3] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(withNull, String.class)).getMessage());
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(snapshotOf(visible, List.of()), String.class));
            assertEquals(5, Matrices.stackHorizontally(oneWider, String.class).columnCount());
            assertEquals(5, Matrices.stackVertically(oneTaller, String.class).rowCount());
        }

        @Test
        void typedOperationsRevalidateCollectionsThatChangeBetweenChecks() {
            final var matrix = Matrix.wrap(new Integer[][] { { 1 } });
            final List<Matrix<Integer>> emptiedAfterSizeCheck = new ArrayList<>(List.of(matrix)) {
                @Override
                public boolean isEmpty() {
                    final boolean empty = super.isEmpty();
                    clear();
                    return empty;
                }
            };
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(emptiedAfterSizeCheck, Integer.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.singletonList(null), Integer.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(nullOnSecondTraversal(matrix), Integer.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(nullOnSecondTraversal(matrix), Integer::sum, Integer.class));
        }

        private static final class SnapshotMutatingCollection<E> extends AbstractCollection<E> {
            private final List<E> advertised;
            private final List<E> snapshotData;
            final AtomicInteger toArrayCalls = new AtomicInteger();

            SnapshotMutatingCollection(final List<E> advertised, final List<E> snapshotData) {
                this.advertised = advertised;
                this.snapshotData = snapshotData;
            }

            @Override
            public Iterator<E> iterator() {
                return advertised.iterator();
            }

            @Override
            public int size() {
                return advertised.size();
            }

            @Override
            public <T> T[] toArray(final T[] a) {
                toArrayCalls.incrementAndGet();
                return snapshotData.toArray(a);
            }
        }

        private static <T> Collection<T> rejectToArraySnapshot(final List<T> items) {
            return new AbstractCollection<>() {
                @Override
                public Iterator<T> iterator() {
                    return items.iterator();
                }

                @Override
                public int size() {
                    return items.size();
                }

                @Override
                public <A> A[] toArray(final A[] destination) {
                    throw new AssertionError("Snapshot toArray must not be called before scalar/type validation");
                }
            };
        }

        @Test
        @SuppressWarnings("deprecation")
        void collectionZipsAndStacksSnapshotOnceAndHandleSizeDriftWithoutNpeOrAioobe() {
            final IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix m2 = IntMatrix.wrap(new int[][] { { 10, 20 }, { 30, 40 } });
            final IntMatrix m3 = IntMatrix.wrap(new int[][] { { 100, 200 }, { 300, 400 } });

            // Concurrent shrink to empty between isEmpty() and toArray(): must throw IllegalArgumentException.
            final SnapshotMutatingCollection<IntMatrix> shrunkToEmpty = new SnapshotMutatingCollection<>(List.of(m1, m2), List.of());
            assertThrows(IllegalArgumentException.class, () -> Matrices.zip(shrunkToEmpty, Integer::sum));
            assertEquals(1, shrunkToEmpty.toArrayCalls.get());

            final SnapshotMutatingCollection<IntMatrix> stackShrunkToEmpty = new SnapshotMutatingCollection<>(List.of(m1, m2), List.of());
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(stackShrunkToEmpty));
            assertEquals(1, stackShrunkToEmpty.toArrayCalls.get());

            // Concurrent shrink from 3 to 2: must combine only the 2 snapshotted matrices (no trailing null NPE).
            final SnapshotMutatingCollection<IntMatrix> shrunk = new SnapshotMutatingCollection<>(List.of(m1, m2, m3), List.of(m1, m2));
            assertEquals(IntMatrix.wrap(new int[][] { { 11, 22 }, { 33, 44 } }), Matrices.zip(shrunk, Integer::sum));
            assertEquals(1, shrunk.toArrayCalls.get());

            // Concurrent grow from 2 to 3: must combine all 3 snapshotted matrices (not truncate at stale size 2).
            final SnapshotMutatingCollection<IntMatrix> grown = new SnapshotMutatingCollection<>(List.of(m1, m2), List.of(m1, m2, m3));
            assertEquals(IntMatrix.wrap(new int[][] { { 111, 222 }, { 333, 444 } }), Matrices.zip(grown, Integer::sum));
            assertEquals(1, grown.toArrayCalls.get());

            // Deprecated Matrix<T> collection zips must snapshot coll only once.
            final Matrix<String> s1 = Matrix.wrap(String.class, new String[][] { { "a", "b" } });
            final Matrix<String> s2 = Matrix.wrap(String.class, new String[][] { { "1", "2" } });
            final SnapshotMutatingCollection<Matrix<String>> deprecatedBinary = new SnapshotMutatingCollection<>(List.of(s1, s2), List.of(s1, s2));
            assertEquals(Matrix.wrap(String.class, new String[][] { { "a1", "b2" } }), Matrices.zip(deprecatedBinary, (x, y) -> x + y));
            assertEquals(1, deprecatedBinary.toArrayCalls.get());

            final SnapshotMutatingCollection<Matrix<String>> deprecatedArray = new SnapshotMutatingCollection<>(List.of(s1, s2), List.of(s1, s2));
            assertEquals(Matrix.wrap(String.class, new String[][] { { "a:1", "b:2" } }),
                    Matrices.zip(deprecatedArray, arr -> arr[0] + ":" + arr[1], true, String.class));
            assertEquals(1, deprecatedArray.toArrayCalls.get());

            // Single-element Matrix<T> binary zip fast path preserves explicit elementType and returns an independent copy.
            final Matrix<CharSequence> singleExplicit = Matrices.zip(List.of(Matrix.copyOf(CharSequence.class, new CharSequence[][] { { "x", "y" } })),
                    (x, y) -> x, CharSequence.class);
            assertEquals(CharSequence.class, singleExplicit.elementType());
            assertArrayEquals(new CharSequence[] { "x", "y" }, singleExplicit.rowCopy(0));
        }

        @Test
        @SuppressWarnings({ "deprecation", "unchecked", "rawtypes" })
        void collectionZipValidationPrecedenceRejectSnapshotParallelIsolationAndTypedCollectionStacks() {
            // 1. Signature-order validation: null element or shape mismatch in coll reported BEFORE null zipFunction or void.class.
            final IntMatrix i1x2 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final IntMatrix i2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals("coll[0] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList((IntMatrix) null), null, String.class)).getMessage());
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(List.of(i1x2, i2x2), null, void.class)).getMessage()
                    .contains("different shapes"));
            assertEquals("coll[0] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList((ByteMatrix) null), null, String.class)).getMessage());
            assertEquals("coll[0] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList((LongMatrix) null), null, String.class)).getMessage());
            assertEquals("coll[0] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(Arrays.asList((DoubleMatrix) null), null, String.class)).getMessage());

            final Matrix<String> s1x2 = Matrix.wrap(String.class, new String[][] { { "a", "b" } });
            final Matrix<String> s2x2 = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            assertEquals("coll[0] is null",
                    assertThrows(IllegalArgumentException.class,
                            () -> Matrices.zip(Arrays.asList((Matrix<String>) null), (Throwables.BinaryOperator<String, RuntimeException>) null, String.class))
                                    .getMessage());
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.zip(List.of(s1x2, s2x2), (Throwables.Function) null, (Class) void.class))
                    .getMessage()
                    .contains("different shapes"));

            // 2. rejectSnapshot: scalar/type arguments validated before coll.toArray(...) on 4-arg/5-arg zip, 3-arg zip, and primitive zip.
            assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(rejectToArraySnapshot(List.of(i1x2)), (Throwables.IntBinaryOperator<RuntimeException>) null));
            assertEquals("Element type cannot be void.class", assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(rejectToArraySnapshot(List.of(s1x2)), arr -> "x", true, (Class) String.class, (Class) void.class)).getMessage());
            assertEquals("Element type cannot be void.class",
                    assertThrows(IllegalArgumentException.class,
                            () -> Matrices.zip(rejectToArraySnapshot(List.of(s1x2)), (Throwables.BinaryOperator) ((a, b) -> a), (Class) void.class))
                                    .getMessage());

            // 3. 3-arg Matrices.zip(coll, BinaryOperator, elementType) element-type compatibility message & singleton covariant widening.
            final Matrix<Number> numbers = Matrix.copyOf(Number.class, new Number[][] { { 1 } });
            final IllegalArgumentException incomp3Arg = assertThrows(IllegalArgumentException.class,
                    () -> Matrices.zip(List.of(numbers), (a, b) -> a, (Class<Number>) (Class) Integer.class));
            assertTrue(incomp3Arg.getMessage().contains("not assignable to element type java.lang.Integer"), incomp3Arg.getMessage());

            final Matrix<Number> covariantLongs = new Matrix<>(new Number[][] { new Long[] { 10L, 20L } });
            final Matrix<Number> widenedCopy = Matrices.zip(List.of(covariantLongs), (a, b) -> a, Number.class);
            widenedCopy.set(0, 0, 2.5d);
            assertEquals(2.5d, widenedCopy.get(0, 0));

            // 4. Parallel callback-array thread confinement & reuse on 5-arg Matrices.zip(..., shareIntermediateArray = true, inputType, targetType).
            final Matrix<Integer> p1 = IntMatrix.random(8, 32, new Random(1)).boxed();
            final Matrix<Integer> p2 = IntMatrix.random(8, 32, new Random(2)).boxed();
            final IdentityHashMap<Integer[], Thread> arrayOwners = new IdentityHashMap<>();
            final Object lock = new Object();
            final Matrix<Integer> zippedPar = Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> Matrices.zip(List.of(p1, p2), arr -> {
                final Thread current = Thread.currentThread();
                synchronized (lock) {
                    final Thread prev = arrayOwners.putIfAbsent(arr, current);
                    assertTrue(prev == null || prev == current, "Parallel 5-arg zip must never share callback arrays across threads");
                }
                return arr[0] + arr[1];
            }, true, Integer.class, Integer.class));
            assertTrue(arrayOwners.size() < 8 * 32, "Thread-confined reuse should allocate far fewer arrays than total cells: " + arrayOwners.size());
            assertEquals(p1.get(3, 7) + p2.get(3, 7), zippedPar.get(3, 7));

            // 5. Explicit-type Matrices.stackVertically / stackHorizontally(Collection, Class) & covariant stackHorizontally.
            final Matrix<Integer> mInt = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Double> mDbl = Matrix.wrap(Double.class, new Double[][] { { 0.5, 1.5 }, { 2.5, 3.5 } });
            final Matrix<Number> vStacked = Matrices.stackVertically(List.of(mInt, mDbl), Number.class);
            assertEquals(Number.class, vStacked.elementType());
            assertEquals(4, vStacked.rowCount());
            vStacked.set(0, 0, 9.25f);
            assertEquals(9.25f, vStacked.get(0, 0));

            final Matrix<Number> hStacked = Matrices.stackHorizontally(List.of(mInt, mDbl), Number.class);
            assertEquals(Number.class, hStacked.elementType());
            assertEquals(4, hStacked.columnCount());
            assertArrayEquals(new Number[] { 1, 2, 0.5, 1.5 }, hStacked.rowCopy(0));
            hStacked.set(0, 0, 9.25f);

            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(rejectToArraySnapshot(List.of(mInt)), (Class) void.class));
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(numbers), (Class<Number>) (Class) Integer.class));

            final Matrix<Number> covHoriz = Matrices.stackHorizontally(List.of(covariantLongs, covariantLongs.copy()));
            covHoriz.set(0, 0, 3.14d);
            assertEquals(Number[].class, covHoriz.unsafeBackingArray()[0].getClass());
        }

        @Test
        @SuppressWarnings("unchecked")
        void collectionZipsReportLaterNullBeforeEarlierShapeMismatchAndNameNullColl() {
            final IntMatrix i2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix i3x3 = IntMatrix.wrap(new int[3][3]);
            final List<IntMatrix> ints = Arrays.asList(i2x2, i3x3, null);
            assertEquals("coll[2] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.zip(ints, Integer::sum)).getMessage());
            assertEquals("coll[2] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.zipToLong(ints, arr -> 0L)).getMessage());
            assertEquals("coll[2] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(ints, arr -> "x", String.class)).getMessage());

            final List<DoubleMatrix> doubles = Arrays.asList(DoubleMatrix.wrap(new double[2][2]), DoubleMatrix.wrap(new double[3][3]), null);
            assertEquals("coll[2] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.zip(doubles, Double::sum)).getMessage());

            final List<Matrix<String>> strings = Arrays.asList(Matrix.wrap(String.class, new String[][] { { "a" } }),
                    Matrix.wrap(String.class, new String[][] { { "a", "b" } }), null);
            assertEquals("coll[2] is null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip(strings, (a, b) -> a + b, String.class)).getMessage());

            // Without a null, the shape mismatch is still reported.
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.zip(List.of(i2x2, i3x3), Integer::sum)).getMessage()
                    .contains("different shapes"));

            // A null collection names the parameter without the "or empty" wording.
            assertEquals("'coll' cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip((Collection<IntMatrix>) null, Integer::sum)).getMessage());
            assertEquals("'coll' cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> Matrices.zip((Collection<Matrix<String>>) null, (a, b) -> a + b, String.class))
                            .getMessage());
        }
    }

    @Nested
    class TypeResolutionAndIndexedMappers {

        @Test
        void commonElementTypeReportsNullMatricesByIndex() {
            @SuppressWarnings("unchecked")
            final Matrix<Integer>[] inputs = (Matrix<Integer>[]) new Matrix<?>[2];
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(inputs)).getMessage().contains("[0]"));
            inputs[0] = Matrix.empty(Integer.class);
            assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(inputs)).getMessage().contains("[1]"));
        }

        @Test
        void commonElementTypePrefersTheNearestSharedSuperclass() {
            assertEquals(AbstractList.class, Matrices.resolveCommonAssignableType(ArrayList.class, Vector.class));
            assertEquals(AbstractList.class, Matrices.resolveCommonAssignableType(Vector.class, ArrayList.class));
        }

        @Test
        void indexedMappersKeepTheirPositionWhenAnIndividualReadFails() {
            final IOException checked = new IOException("mapper failed");
            try (var stream = Matrices.mapIndices(2, 2, (row, column) -> {
                if (row == 0 && column == 0) {
                    throw checked;
                }
                return row * 2 + column;
            }, false)) {
                final var it = stream.iterator();
                assertSame(checked, assertThrows(RuntimeException.class, it::next).getCause());
                assertArrayEquals(new Integer[] { 1, 2, 3 }, it.toArray(new Integer[0]));
                final Integer[] empty = {};
                assertSame(empty, it.toArray(empty));
            }

            try (var stream = Matrices.mapIndicesToInt(2, 2, (row, column) -> {
                if (row == 0 && column == 0) {
                    throw checked;
                }
                return row * 2 + column;
            }, false)) {
                final var it = stream.iterator();
                assertSame(checked, assertThrows(RuntimeException.class, it::nextInt).getCause());
                assertArrayEquals(new int[] { 1, 2, 3 }, it.toList().toArray());
                assertArrayEquals(new int[0], it.toArray());
            }
        }

        @Test
        void gappedIndexWindowsAvoidInvokingTheMapperOnDiscardedCells() {
            final List<Integer> mapped = new ArrayList<>();
            final List<List<Integer>> windows = new ArrayList<>();
            Matrices.mapIndices(2, 3, (row, column) -> {
                final int index = row * 3 + column;
                mapped.add(index);
                return index;
            }, false).forEachPair(3, (first, second) -> windows.add(List.of(first, second)));
            assertEquals(List.of(List.of(0, 1), List.of(3, 4)), windows);
            assertEquals(List.of(0, 1, 3, 4), mapped);
        }

        @Test
        void emptyKernelRangesCreateNoScratchAndInvokeNoActions() {
            Matrices.matrixMultiplyExactInParallel(2, 0, Integer.BYTES, width -> fail("scratch for empty product"),
                    (scratch, fromRow, toRow, fromColumn, toColumn) -> fail("empty product reached kernel"));
            Matrices.forEachBlockInParallel(2, 2, 1, 3, Integer.BYTES, (fromRow, toRow, fromColumn, toColumn) -> fail("empty region reached block action"));
        }
    }
}
