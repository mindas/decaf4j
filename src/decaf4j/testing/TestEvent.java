package decaf4j.testing;

import decaf4j.models.JsonData;

/**
 * What decaf4j's test runner ({@code runner/decaf4j/testrunner}) says as it runs a project's tests, a JSON object a line.
 * A test or a suite is named by the {@code id} the runner gives it.
 */
public sealed interface TestEvent {

    /**
     * The runner is there: its first words, with the token it was given.
     */
    value record Hello(String token, String framework) implements TestEvent {
    }

    /**
     * There is a test or a suite, under {@code parent} or, when that is null, right under the run. {@code className} and
     * {@code method} are where it is in the sources, with the method's {@code parameters} separated by commas (null when
     * JUnit does not say, as JUnit 4 does not); null for what is not a class or a method.
     */
    value record Added(String id,
                       String parent,
                       String name,
                       boolean suite,
                       String className,
                       String method,
                       String parameters) implements TestEvent {
    }

    /**
     * The tests known before any runs have all been added.
     */
    value record Ready() implements TestEvent {
    }

    value record Started(String id) implements TestEvent {
    }

    value record Skipped(String id, String reason) implements TestEvent {
    }

    /**
     * A test or suite ended, after {@code micros} microseconds, or -1. For one that failed, or was aborted by an
     * assumption, {@code failure} says why.
     */
    value record Finished(String id, Outcome outcome, long micros, Failure failure) implements TestEvent {
    }

    /**
     * A test printed something; {@code id} is null for what was printed outside any.
     */
    value record Printed(String id, String text, boolean error) implements TestEvent {
    }

    /**
     * Something asked for could not be run.
     */
    value record Problem(String text) implements TestEvent {
    }

    value record Done() implements TestEvent {
    }

    enum Outcome {
        PASSED,
        FAILED,
        ABORTED
    }

    /**
     * Why a test failed: the exception's message and stack trace, and the values an assertion compared, or null.
     */
    value record Failure(String message, String trace, String expected, String actual) {

        public boolean hasDifference() {
            return (expected != null) && (actual != null);
        }
    }

    /**
     * The event a line holds; null for one this decaf4j does not know. Throws {@link IllegalArgumentException} when the
     * line is not JSON.
     */
    static TestEvent parse(String line) {
        var json = JsonData.parse(line);
        var id = JsonData.string(json, "id", null);
        return switch (JsonData.string(json, "event", "")) {
            case "hello" -> new Hello(JsonData.string(json, "token", ""), JsonData.string(json, "framework", ""));
            case "add" -> new Added(
                id,
                JsonData.string(json, "parent", null),
                JsonData.string(json, "name", ""),
                JsonData.string(json, "kind", "").equals("suite"),
                JsonData.string(json, "class", null),
                JsonData.string(json, "method", null),
                JsonData.string(json, "parameters", null)
            );
            case "ready" -> new Ready();
            case "start" -> new Started(id);
            case "skip" -> new Skipped(id, JsonData.string(json, "reason", null));
            case "finish" -> {
                var outcome = switch (JsonData.string(json, "status", "")) {
                    case "passed" -> Outcome.PASSED;
                    case "aborted" -> Outcome.ABORTED;
                    default -> Outcome.FAILED;
                };
                var trace = JsonData.string(json, "trace", null);
                var failure = (trace == null) ? null : new Failure(
                    JsonData.string(json, "message", ""),
                    trace,
                    JsonData.string(json, "expected", null),
                    JsonData.string(json, "actual", null)
                );
                yield new Finished(id, outcome, micros(JsonData.string(json, "micros", "")), failure);
            }
            case "out" -> new Printed(id, JsonData.string(json, "text", ""), false);
            case "err" -> new Printed(id, JsonData.string(json, "text", ""), true);
            case "problem" -> new Problem(JsonData.string(json, "text", ""));
            case "done" -> new Done();
            default -> null;
        };
    }

    private static long micros(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException _) {
            return -1;
        }
    }
}
