package decaf4j.testing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A test, or a suite of them, in the tree of a run's results. Identity class: it changes as the run goes on, on the event
 * dispatch thread.
 */
public final class TestNode {

    /**
     * How a test stands. A suite's is that of the tests in it: failed when one has, running while one runs.
     */
    public enum State {
        WAITING,
        RUNNING,
        PASSED,
        FAILED,

        /**
         * An assumption did not hold, so it did not run to its end.
         */
        ABORTED,

        /**
         * Not run, as it is disabled.
         */
        SKIPPED,

        /**
         * The run ended before it did.
         */
        STOPPED
    }

    private final String id;
    private final TestNode parent;
    private final String name;
    private final boolean suite;
    private final String className;
    private final String method;
    private final String parameters;
    private final List<TestNode> children = new ArrayList<>();
    State own = State.WAITING;
    long micros = -1;
    TestEvent.Failure failure;
    String reason;

    /**
     * How many of the tests in it, or itself, are in each state, by the state's ordinal.
     */
    private final int[] counts = new int[State.values().length];

    /**
     * How many suites in it, itself included, failed as a whole, as when {@code @BeforeAll} throws.
     */
    private int failedSuites;

    TestNode(TestNode parent, TestEvent.Added added) {
        this.parent = parent;
        id = added.id();
        name = added.name();
        suite = added.suite();
        className = added.className();
        method = added.method();
        parameters = added.parameters();
        if (!suite) {
            count(State.WAITING, 1);
        }
        if (parent != null) {
            parent.children.add(this);
        }
    }

    private void count(State state, int by) {
        for (var each = this; each != null; each = each.parent) {
            each.counts[state.ordinal()] += by;
        }
    }

    void become(State state) {
        if (suite) {
            if ((own != State.FAILED) && (state == State.FAILED)) {
                for (var each = this; each != null; each = each.parent) {
                    each.failedSuites++;
                }
            }
        } else {
            count(own, -1);
            count(state, 1);
        }
        own = state;
    }

    public String id() {
        return id;
    }

    public TestNode parent() {
        return parent;
    }

    public String name() {
        return name;
    }

    public boolean isSuite() {
        return suite;
    }

    /**
     * The class it is, or is in, by the name the JVM gives it; null when it is neither.
     */
    public String className() {
        return className;
    }

    public String method() {
        return method;
    }

    public List<TestNode> children() {
        return Collections.unmodifiableList(children);
    }

    /**
     * How many of its tests are in a state.
     */
    public int count(State state) {
        return counts[state.ordinal()];
    }

    public int tests() {
        var sum = 0;
        for (var each : counts) {
            sum += each;
        }
        return sum;
    }

    public State state() {
        if (!suite) {
            return own;
        }
        if ((failedSuites > 0) || (count(State.FAILED) > 0)) {
            return State.FAILED;
        }
        if (count(State.RUNNING) > 0) {
            return State.RUNNING;
        }
        if (count(State.WAITING) > 0) {
            return (own == State.RUNNING) ? State.RUNNING : State.WAITING;
        }
        if (count(State.STOPPED) > 0) {
            return State.STOPPED;
        }
        if (count(State.PASSED) > 0) {
            return State.PASSED;
        }
        if (count(State.ABORTED) > 0) {
            return State.ABORTED;
        }
        if (count(State.SKIPPED) > 0) {
            return State.SKIPPED;
        }
        return own;
    }

    /**
     * Whether it failed itself, rather than a test in it.
     */
    public boolean failed() {
        return own == State.FAILED;
    }

    /**
     * How long it took, in microseconds: for a suite JUnit gave no time, its tests' time together; -1 when unknown.
     */
    public long micros() {
        if ((micros >= 0) || children.isEmpty()) {
            return micros;
        }
        var sum = -1L;
        for (var child : children) {
            var time = child.micros();
            if (time >= 0) {
                sum = Math.max(0, sum) + time;
            }
        }
        return sum;
    }

    /**
     * Why it failed or was aborted, or null.
     */
    public TestEvent.Failure failure() {
        return failure;
    }

    /**
     * Why it was skipped, or null.
     */
    public String reason() {
        return reason;
    }

    /**
     * Whether it is {@code other} or in it.
     */
    public boolean isIn(TestNode other) {
        for (var each = this; each != null; each = each.parent) {
            if (each == other) {
                return true;
            }
        }
        return false;
    }

    /**
     * What to select to run it again: a method, a class, or, for one of a method's invocations or a dynamic test, JUnit's
     * id of it. Null when nothing names it.
     */
    public TestSelector selector() {
        // An invocation is under its method, but in JUnit 4, which numbers it in its name.
        var invocation = !suite && (((parent != null) && (parent.method != null)) || name.endsWith("]"));
        if (id.startsWith("[engine:") && (invocation || (className == null))) {
            return new TestSelector.Id(id);
        }
        if (method != null) {
            return new TestSelector.Method(className, method, parameters);
        }
        return (className == null) ? null : new TestSelector.Type(className);
    }

    @Override
    public String toString() {
        return name;
    }
}
