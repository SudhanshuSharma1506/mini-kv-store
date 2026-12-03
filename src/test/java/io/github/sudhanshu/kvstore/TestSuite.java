package io.github.sudhanshu.kvstore;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

public final class TestSuite {

    private TestSuite() {
    }

    public static void main(String[] args) throws Exception {
        List<Class<?>> testClasses = List.of(
                WalEngineTests.class,
                TcpServerTests.class
        );

        int passed = 0;
        int failed = 0;

        for (Class<?> testClass : testClasses) {
            var constructor = testClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            for (Method method : testClass.getDeclaredMethods()) {
                if (!method.isSynthetic() && method.getParameterCount() == 0 && method.getReturnType() == void.class) {
                    method.setAccessible(true);
                    Object instance = constructor.newInstance();
                    String name = testClass.getSimpleName() + "#" + method.getName();
                    try {
                        method.invoke(instance);
                        passed++;
                        System.out.println("[PASS] " + name);
                    } catch (InvocationTargetException ex) {
                        failed++;
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        System.err.println("[FAIL] " + name + ": " + cause.getMessage());
                        cause.printStackTrace(System.err);
                    }
                }
            }
        }

        System.out.printf("%nTest summary: %d passed, %d failed%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
