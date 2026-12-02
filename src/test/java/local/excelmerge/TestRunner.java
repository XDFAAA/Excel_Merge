package local.excelmerge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class TestRunner {
    private static int passed;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) {
        SheetNameRulesTest.runAll();
        WorkbookWriterTest.runAll();
        ResultsModelTest.runAll();

        System.out.println("Unit tests completed: " + passed + " passed, " + failures.size() + " failed.");
        if (!failures.isEmpty()) {
            for (String failure : failures) {
                System.err.println("FAIL: " + failure);
            }
            System.exit(1);
        }
    }

    @FunctionalInterface
    interface TestBody {
        void run() throws Exception;
    }

    static void test(String name, TestBody body) {
        try {
            body.run();
            passed++;
        } catch (Throwable error) {
            failures.add(name + " -> " + error);
            error.printStackTrace(System.err);
        }
    }

    static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " (expected=<" + expected + ">, actual=<" + actual + ">)");
        }
    }

    static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static void assertFalse(boolean condition, String message) {
        if (condition) {
            throw new AssertionError(message);
        }
    }

    static void assertThrows(Class<? extends Throwable> expected, TestBody body, String message) {
        try {
            body.run();
        } catch (Throwable actual) {
            if (expected.isInstance(actual)) {
                return;
            }
            throw new AssertionError(message + " (expected " + expected.getName() + ", got " + actual + ")", actual);
        }
        throw new AssertionError(message + " (expected " + expected.getName() + " but nothing was thrown)");
    }
}
