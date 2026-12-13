package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatricesTypeResolutionTest extends MatrixTestSupport {

    static class OptionalType {
    }

    static class Parent {
        public OptionalType optionalValue() {
            return null;
        }
    }

    static class Left extends Parent {
    }

    static class Right extends Parent {
    }

    static class Third extends Parent {
    }

    interface First {
    }

    interface Second {
        OptionalType optionalValue();
    }

    abstract static class FirstThenSecond implements First, Second {
    }

    abstract static class SecondThenFirst implements Second, First {
    }

    // The JVM can load both a common supertype and its subclasses before resolving
    // every method's return type. Simulate an absent optional dependency at that point.
    private static URLClassLoader withoutOptionalType() {
        final URL tests = MatricesTypeResolutionTest.class.getProtectionDomain().getCodeSource().getLocation();
        return new URLClassLoader(new URL[] { tests }, ClassLoader.getPlatformClassLoader()) {
            @Override
            protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                if (name.equals(OptionalType.class.getName())) {
                    throw new ClassNotFoundException(name);
                }

                return super.loadClass(name, resolve);
            }
        };
    }

    @Test
    @SuppressWarnings({ "deprecation", "rawtypes", "unchecked" })
    void inferredStacksAndFoldsDoNotRequireUnrelatedSuperclassMethodSignatures() throws Exception {
        try (var loader = withoutOptionalType()) {
            final Class<?> parent = loader.loadClass(Parent.class.getName());
            final Class<?> left = loader.loadClass(Left.class.getName());
            final Class<?> right = loader.loadClass(Right.class.getName());
            final Class<?> third = loader.loadClass(Third.class.getName());
            assertThrows(NoClassDefFoundError.class, parent::getMethods);

            final Matrix<Object> a = (Matrix) Matrix.empty(left);
            final Matrix<Object> b = (Matrix) Matrix.empty(right);
            final Matrix<Object> c = (Matrix) Matrix.empty(third);
            assertSame(parent, a.stackHorizontally(b).elementType());
            assertSame(parent, Matrices.stackVertically(List.of(a, b, c)).elementType());
            assertSame(parent, Matrices.zip(List.of(c, b, a), (x, y) -> x).elementType());
            assertSame(parent.arrayType(), Matrices.resolveCommonAssignableType(left.arrayType(), right.arrayType()));
        }
    }

    @Test
    void disjointTypesRetainTheirCommonArrayDimensionsInEitherOrder() {
        // Two unrelated interfaces have no superinterface in common. Two unrelated
        // concrete classes have only Object in common. Both paths preserve array rank.
        for (final Class<?>[] types : List.of(new Class<?>[] { First.class, Second.class }, new Class<?>[] { Left.class, OptionalType.class })) {
            final Class<?> a = types[0].arrayType().arrayType();
            final Class<?> b = types[1].arrayType().arrayType();
            assertSame(Object[][].class, Matrices.resolveCommonAssignableType(a, b));
            assertSame(Object[][].class, Matrices.resolveCommonAssignableType(b, a));
        }
    }

    @Test
    void unresolvedInterfaceSignaturesUseAnOrderIndependentTieBreak() throws Exception {
        // With all signatures present, the interface with more methods still wins.
        assertSame(Second.class, Matrices.resolveCommonAssignableType(FirstThenSecond.class, SecondThenFirst.class));

        try (var loader = withoutOptionalType()) {
            final Class<?> first = loader.loadClass(First.class.getName());
            final Class<?> a = loader.loadClass(FirstThenSecond.class.getName());
            final Class<?> b = loader.loadClass(SecondThenFirst.class.getName());
            assertSame(first, Matrices.resolveCommonAssignableType(a, b));
            assertSame(first, Matrices.resolveCommonAssignableType(b, a));
        }
    }
}
