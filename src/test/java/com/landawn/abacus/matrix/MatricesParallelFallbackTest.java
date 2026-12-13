package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet;

class MatricesParallelFallbackTest extends MatrixTestSupport {

    @Test
    void missingParallelStreamImplementationFallsBackToSequentialBlocks() throws Exception {
        final URL[] locations = { location(Matrices.class), location(FallbackProbe.class), location(N.class), location(Sheet.class) };

        // Load both Matrices and the dependency in isolation so parallel availability is detected afresh.
        try (var loader = new URLClassLoader(locations, ClassLoader.getPlatformClassLoader()) {
            @Override
            protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                if ("com.landawn.abacus.util.stream.ParallelIteratorIntStream".equals(name)) {
                    throw new ClassNotFoundException(name);
                }
                return super.loadClass(name, resolve);
            }
        }) {
            final var probe = loader.loadClass(FallbackProbe.class.getName()).getDeclaredMethod("run");
            probe.setAccessible(true);
            assertEquals(List.of(false, false, false, List.of(0, 2, 0, 3), List.of(2, 4, 1, 3), List.of(0, 1, 2, 3, 4, 5)), probe.invoke(null));
        }
    }

    private static URL location(final Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    public static class FallbackProbe {
        public static List<?> run() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final List<Integer> multiply = new ArrayList<>();
            final List<Integer> blocks = new ArrayList<>();
            final List<Integer> exact = new ArrayList<>();
            final Thread caller = Thread.currentThread();
            Matrices.matrixMultiplyInParallel(2, 3, Integer.BYTES, (r0, r1, c0, c1) -> multiply.addAll(List.of(r0, r1, c0, c1)));
            Matrices.forEachBlockInParallel(2, 4, 1, 3, Integer.BYTES, (r0, r1, c0, c1) -> blocks.addAll(List.of(r0, r1, c0, c1)));
            Matrices.matrixMultiplyExactInParallel(2, 3, Integer.BYTES, width -> null, (scratch, r0, r1, c0, c1) -> {
                if (Thread.currentThread() != caller) {
                    throw new AssertionError("fallback ran on a worker thread");
                }
                for (int row = r0; row < r1; row++) {
                    for (int column = c0; column < c1; column++) {
                        exact.add(row * 3 + column);
                    }
                }
            });
            final boolean outer = Matrices.shouldRunOuterProductInParallel(ByteMatrix.wrap(new byte[] { 1 }), 10000, i -> {
                throw new AssertionError("The sequential fallback must skip sampling");
            });
            return List.of(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunInParallel(IntMatrix.empty()), outer, multiply, blocks, exact);
        }
    }
}
