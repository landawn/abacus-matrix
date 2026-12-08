package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.IntIterator;
import com.landawn.abacus.util.Sheet.Point;

/**
 * Pins the package-level claims that review pass 31 added to or corrected in {@code package-info.java} and
 * {@link ParallelMode}: each test executes the documented statement against the implementation.
 */
class SupportFilesReviewPass31Test extends MatrixTestSupport {

    // ---- package-info: the closing example ----

    @Test
    public void packageExample_wrapSharesRows_copyOfOwnsRows_andProductValues() {
        final int[][] source = { { 1, 2, 3 }, { 4, 5, 6 } };

        final IntMatrix wrapped = IntMatrix.wrap(source);
        final IntMatrix owned = IntMatrix.copyOf(source);
        source[0][0] = 10;

        assertEquals(10, wrapped.get(0, 0));
        assertEquals(1, owned.get(0, 0));

        final IntMatrix right = IntMatrix.wrap(new int[][] { { 7, 8 }, { 9, 10 }, { 11, 12 } });
        final IntMatrix product = owned.matrixMultiply(right);

        assertEquals(2, product.rowCount());
        assertEquals(2, product.columnCount());
        assertArrayEquals(new int[][] { { 58, 64 }, { 139, 154 } }, product.unsafeBackingArray());
        assertEquals("[[58, 64], [139, 154]]", product.toString());
    }

    // ---- package-info: "Matrix types" (BooleanMatrix converts to a 0/1 IntMatrix) ----

    @Test
    public void booleanMatrix_convertsToZeroOneIntMatrix() {
        final IntMatrix converted = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }).toIntMatrix();

        assertArrayEquals(new int[][] { { 1, 0 }, { 0, 1 } }, converted.unsafeBackingArray());
    }

    // ---- package-info: a zero-row array loses its column count; Matrix.empty(Class, int) keeps it ----

    @Test
    public void zeroRowArray_wrapsAsZeroByZero_emptyWithColumnCountKeepsIt() {
        final String[][] zeroRows = Matrices.newMatrixArray(0, 3, String.class);

        final Matrix<String> wrapped = Matrix.wrap(String.class, zeroRows);
        assertEquals(0, wrapped.rowCount());
        assertEquals(0, wrapped.columnCount());

        final Matrix<String> zeroByThree = Matrix.empty(String.class, 3);
        assertEquals(0, zeroByThree.rowCount());
        assertEquals(3, zeroByThree.columnCount());
        assertEquals(String.class, zeroByThree.elementType());
        assertEquals(3, zeroByThree.columnStreams().count());
    }

    // ---- package-info: unsafeBackingArray() returns a new outer array over the live rows ----

    @Test
    public void unsafeBackingArray_rowsAreLive_outerArrayIsNew() {
        final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });

        final int[][] outer = matrix.unsafeBackingArray();
        assertNotSame(outer, matrix.unsafeBackingArray());
        assertSame(matrix.rowView(0), outer[0]);

        outer[0][0] = 10;
        assertEquals(10, matrix.get(0, 0));

        outer[1] = new int[] { 99, 99 };
        assertEquals(3, matrix.get(1, 0));
    }

    // ---- package-info: "Exceptions and null handling", first paragraph ----

    @Test
    public void exceptions_invalidArgumentValues_throwIllegalArgumentException() {
        final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

        assertThrows(IllegalArgumentException.class, () -> m.resize(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> IntMatrix.range(0, 5, 0));
        assertThrows(IllegalArgumentException.class, () -> m.add(IntMatrix.wrap(new int[][] { { 1 } })));
        assertThrows(IllegalArgumentException.class, () -> m.matrixMultiply(m));
        assertThrows(IllegalArgumentException.class, () -> m.repeatMatrix(Integer.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> m.pad(Integer.MAX_VALUE, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[] { 1 }, new int[] { 1, 2 }));

        final int[] row = { 1, 2 };
        assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(row, row));
        assertEquals(2, IntMatrix.copyOf(row, row).rowCount());
    }

    @Test
    public void exceptions_indexesOutsideTheMatrix_throwIndexOutOfBounds_getSetThrowTheArraySubclass() {
        final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

        assertEquals(IndexOutOfBoundsException.class, assertThrows(IndexOutOfBoundsException.class, () -> m.rowView(2)).getClass());
        assertEquals(IndexOutOfBoundsException.class, assertThrows(IndexOutOfBoundsException.class, () -> m.columnCopy(-1)).getClass());
        assertEquals(IndexOutOfBoundsException.class, assertThrows(IndexOutOfBoundsException.class, () -> m.copyRows(2, 1)).getClass());
        assertEquals(IndexOutOfBoundsException.class, assertThrows(IndexOutOfBoundsException.class, () -> m.valueAbove(9, 0)).getClass());
        assertEquals(IndexOutOfBoundsException.class, assertThrows(IndexOutOfBoundsException.class, () -> m.copyFrom(-1, 0, new int[][] { { 1 } })).getClass());

        assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.get(2, 0));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.set(0, 3, 1));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.get(Point.of(2, 0)));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.set(Point.of(0, 3), 1));
    }

    @Test
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public void exceptions_exactOverflow_arrayStore_exhaustedIterator() {
        final IntMatrix max = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE } });
        final IntMatrix one = IntMatrix.wrap(new int[][] { { 1 } });
        assertThrows(ArithmeticException.class, () -> max.addExact(one));
        assertThrows(ArithmeticException.class, () -> max.matrixMultiplyExact(IntMatrix.wrap(new int[][] { { 2 } })));

        final Matrix<Object> raw = (Matrix) Matrix.wrap(String.class, new String[][] { { "a" } });
        assertThrows(ArrayStoreException.class, () -> raw.set(0, 0, Integer.valueOf(1)));

        final IntIterator it = one.rowMajorStream().iterator();
        assertEquals(1, it.nextInt());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::nextInt);
    }

    // ---- package-info "Traversal and parallel execution" and ParallelMode class doc ----

    @Test
    public void everyThreadStartsInForceOff() throws InterruptedException {
        Matrices.setParallelMode(ParallelMode.FORCE_ON);

        final ParallelMode[] seen = new ParallelMode[1];
        final Thread thread = new Thread(() -> seen[0] = Matrices.getParallelMode());
        thread.start();
        thread.join();

        assertEquals(ParallelMode.FORCE_OFF, seen[0]);
        assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
    }

    @Test
    public void explicitInParallelFalse_ignoresForceOn() {
        Matrices.setParallelMode(ParallelMode.FORCE_ON);

        final Thread caller = Thread.currentThread();
        final List<Integer> visited = new ArrayList<>();
        final AtomicInteger offThread = new AtomicInteger();

        Matrices.forEachIndices(300, 300, (i, j) -> {
            if (Thread.currentThread() != caller) {
                offThread.incrementAndGet();
            }

            visited.add(i * 300 + j);
        }, false);

        assertEquals(0, offThread.get());
        assertEquals(90_000, visited.size());

        for (int k = 0; k < visited.size(); k++) {
            assertEquals(k, visited.get(k));
        }
    }

    @Test
    public void explicitInParallelTrue_ignoresForceOff() {
        // With one processor the parallel path hands the whole grid to a single block on the caller, so there is no
        // worker thread to observe.
        assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED && Runtime.getRuntime().availableProcessors() > 1);
        assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());

        final Thread caller = Thread.currentThread();
        final AtomicInteger visits = new AtomicInteger();
        final AtomicInteger offThread = new AtomicInteger();

        Matrices.forEachIndices(300, 300, (i, j) -> {
            visits.incrementAndGet();

            if (Thread.currentThread() != caller) {
                offThread.incrementAndGet();
            }
        }, true);

        assertEquals(90_000, visits.get());
        assertTrue(offThread.get() > 0, "an explicit inParallel=true traversal should run callbacks on worker threads under FORCE_OFF");
    }

    @Test
    public void callWithParallelMode_appliesModeAndRestores() {
        final ParallelMode inside = Matrices.callWithParallelMode(ParallelMode.AUTO, Matrices::getParallelMode);

        assertEquals(ParallelMode.AUTO, inside);
        assertEquals(ParallelMode.FORCE_OFF, Matrices.getParallelMode());
    }

    @Test
    public void parallelCallbacks_onWorkerThreads_seeTheWorkersOwnMode() {
        assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED && Runtime.getRuntime().availableProcessors() > 1);
        Matrices.setParallelMode(ParallelMode.FORCE_ON);

        final Thread caller = Thread.currentThread();
        final IntMatrix probe = IntMatrix.wrap(new int[][] { { 1 } });
        final IntMatrix big = IntMatrix.wrap(new int[300][300]);
        final ConcurrentLinkedQueue<ParallelMode> workerModes = new ConcurrentLinkedQueue<>();
        final List<Boolean> workerNestedParallel = Collections.synchronizedList(new ArrayList<>());

        big.forEachIndices((i, j) -> {
            if (Thread.currentThread() != caller && j == 0) {
                workerModes.add(Matrices.getParallelMode());
                workerNestedParallel.add(Matrices.shouldRunInParallel(probe, Long.MAX_VALUE));
            }
        });

        assertFalse(workerModes.isEmpty(), "a FORCE_ON traversal of 300 x 300 cells should run callbacks on worker threads");
        assertTrue(workerModes.stream().allMatch(mode -> mode == ParallelMode.FORCE_OFF), workerModes::toString);
        assertTrue(workerNestedParallel.stream().noneMatch(Boolean::booleanValue));
        assertEquals(ParallelMode.FORCE_ON, Matrices.getParallelMode());
    }

    // ---- every main source: no Unicode escapes in comments ----

    // Built by concatenation so this source file itself contains no backslash-u sequence (javac would translate it).
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\" + "u+[0-9A-Fa-f]{4}");

    /** Finds the main source package from the working directory, or else from where the test classes were compiled. */
    private static Path mainSourcePackage() throws URISyntaxException {
        final Path relative = Path.of("src", "main", "java", "com", "landawn", "abacus", "matrix");

        if (Files.isDirectory(relative)) {
            return relative;
        }

        // Maven compiles tests to target/test-classes, two levels below the project root.
        Path dir = Path.of(SupportFilesReviewPass31Test.class.getProtectionDomain().getCodeSource().getLocation().toURI());

        for (int up = 0; up < 3 && dir != null; up++, dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve(relative))) {
                return dir.resolve(relative);
            }
        }

        return null;
    }

    /**
     * javac translates Unicode escapes before tokenizing (JLS 3.3), so an escape written in a comment or Javadoc example
     * reaches the rendered documentation as the raw character: FloatMatrix's {@code from(char[][])} example and, in an
     * earlier pass, 65 CharMatrix examples rendered that way.
     */
    @Test
    public void mainSourceCommentsContainNoUnicodeEscapes() throws IOException, URISyntaxException {
        final Path sources = mainSourcePackage();
        assumeTrue(sources != null, "main sources not found from " + Path.of("").toAbsolutePath());

        final List<String> offending = new ArrayList<>();
        final List<Path> files;

        try (Stream<Path> listing = Files.list(sources)) {
            files = listing.filter(file -> file.toString().endsWith(".java")).sorted().toList();
        }

        assertFalse(files.isEmpty(), "no sources in " + sources);

        for (final Path file : files) {
            final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);

            for (int i = 0; i < lines.size(); i++) {
                final String trimmed = lines.get(i).trim();
                final boolean comment = trimmed.startsWith("*") || trimmed.startsWith("/*") || trimmed.startsWith("//");

                if (comment && UNICODE_ESCAPE.matcher(trimmed).find()) {
                    offending.add(file.getFileName() + ":" + (i + 1) + ": " + trimmed);
                }
            }
        }

        assertTrue(offending.isEmpty(), "Unicode escapes in comments: " + offending);
    }

    // ---- cs: validation messages name the parameter, like every other null-argument message ----

    @Test
    public void nullMatrixArraysAndDiagonalsReportTheParameterNames() {
        final List<Runnable> nullArrays = List.of(() -> BooleanMatrix.wrap((boolean[][]) null), () -> ByteMatrix.wrap((byte[][]) null),
                () -> CharMatrix.wrap((char[][]) null), () -> ShortMatrix.wrap((short[][]) null), () -> IntMatrix.wrap((int[][]) null),
                () -> LongMatrix.wrap((long[][]) null), () -> FloatMatrix.wrap((float[][]) null), () -> DoubleMatrix.wrap((double[][]) null),
                () -> Matrix.wrap((String[][]) null), () -> IntMatrix.copyOf((int[][]) null), () -> IntMatrix.from((byte[][]) null),
                () -> LongMatrix.from((int[][]) null), () -> FloatMatrix.from((long[][]) null), () -> DoubleMatrix.from((float[][]) null));

        for (final Runnable call : nullArrays) {
            assertEquals("'a' cannot be null", assertThrows(IllegalArgumentException.class, call::run).getMessage());
        }

        final List<Runnable> nullDiagonals = List.of(() -> BooleanMatrix.ofDiagonals(null, null), () -> ByteMatrix.ofDiagonals(null, null),
                () -> CharMatrix.ofDiagonals(null, null), () -> ShortMatrix.ofDiagonals(null, null), () -> IntMatrix.ofDiagonals(null, null),
                () -> LongMatrix.ofDiagonals(null, null), () -> FloatMatrix.ofDiagonals(null, null), () -> DoubleMatrix.ofDiagonals(null, null),
                () -> Matrix.ofDiagonals((String[]) null, (String[]) null));

        for (final Runnable call : nullDiagonals) {
            assertEquals("Both 'mainDiagonal' and 'antiDiagonal' cannot be null", assertThrows(IllegalArgumentException.class, call::run).getMessage());
        }
    }
}
