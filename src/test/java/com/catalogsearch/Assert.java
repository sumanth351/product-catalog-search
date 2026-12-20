package com.catalogsearch;

import java.util.Objects;

/**
 * Lightweight zero-dependency test assertions.
 */
public final class Assert {
    private Assert() {
    }

    public static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("Expected true: " + message);
        }
    }

    public static void assertFalse(boolean condition, String message) {
        if (condition) {
            throw new AssertionError("Expected false: " + message);
        }
    }

    public static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " | expected=<" + expected + "> actual=<" + actual + ">");
        }
    }

    public static void assertNear(double expected, double actual, double epsilon, String message) {
        if (Math.abs(expected - actual) > epsilon) {
            throw new AssertionError(message + " | expected=<" + expected + "> actual=<" + actual + "> eps=" + epsilon);
        }
    }

    public static void assertGreater(double a, double b, String message) {
        if (!(a > b)) {
            throw new AssertionError(message + " | expected " + a + " > " + b);
        }
    }

    public static void assertThrows(Class<? extends Throwable> expectedType, Runnable action, String message) {
        try {
            action.run();
        } catch (Throwable t) {
            if (expectedType.isInstance(t)) {
                return;
            }
            throw new AssertionError(
                    message + " | expected exception " + expectedType.getSimpleName()
                            + " but got " + t.getClass().getSimpleName() + ": " + t.getMessage(),
                    t
            );
        }
        throw new AssertionError(message + " | expected exception " + expectedType.getSimpleName() + " but nothing was thrown");
    }
}
