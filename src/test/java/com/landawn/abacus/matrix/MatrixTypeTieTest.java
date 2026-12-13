package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatrixTypeTieTest extends MatrixTestSupport {
    public interface Marker {
    }

    public interface X1 extends Marker {
    }

    public interface X2 extends Marker {
    }

    public interface Y1 extends Marker {
    }

    public interface Y2 extends Marker {
    }

    public interface First extends X1, Y1 {
    }

    public interface Second extends Y2, X2 {
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked", "deprecation" })
    void aTieBetweenDistinctInterfacesWithTheSameNameCannotDependOnDiscoveryOrder() throws Exception {
        final URL[] tests = { MatrixTypeTieTest.class.getProtectionDomain().getCodeSource().getLocation() };
        // Two independent libraries each load their own Marker. Both are inherited through
        // different paths, in opposite orders, with equal distances and method counts.
        try (var x = new URLClassLoader(tests, ClassLoader.getPlatformClassLoader());
             var y = new URLClassLoader(tests, ClassLoader.getPlatformClassLoader());
             var bridge = new URLClassLoader(tests, ClassLoader.getPlatformClassLoader()) {
                 @Override
                 protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                     if (name.equals(X1.class.getName()) || name.equals(X2.class.getName())) {
                         return x.loadClass(name);
                     }
                     if (name.equals(Y1.class.getName()) || name.equals(Y2.class.getName())) {
                         return y.loadClass(name);
                     }
                     return super.loadClass(name, resolve);
                 }
             }) {
            assertNotSame(x.loadClass(Marker.class.getName()), y.loadClass(Marker.class.getName()));
            final Class<?> first = bridge.loadClass(First.class.getName());
            final Class<?> second = bridge.loadClass(Second.class.getName());
            assertSame(Object.class, Matrices.resolveCommonAssignableType(first, second));
            assertSame(Object.class, Matrices.resolveCommonAssignableType(second, first));
            assertSame(Object[].class, Matrices.resolveCommonAssignableType(first.arrayType(), second.arrayType()));
            assertSame(Object[].class, Matrices.resolveCommonAssignableType(second.arrayType(), first.arrayType()));

            final Matrix<Object> a = (Matrix) Matrix.empty(first);
            final Matrix<Object> b = (Matrix) Matrix.empty(second);
            assertSame(Object.class, a.stackVertically(b).elementType());
            assertSame(Object.class, b.stackVertically(a).elementType());
            assertSame(Object.class, Matrices.zip(List.of(a, b), (left, right) -> left).elementType());
            assertSame(Object.class, Matrices.zip(List.of(b, a), (left, right) -> left).elementType());
        }
    }
}
