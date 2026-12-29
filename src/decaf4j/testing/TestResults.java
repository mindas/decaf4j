package decaf4j.testing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The results of a run of tests, as its events make them: the tree of suites and tests, and what they printed, in order.
 * Identity class: it changes as the run goes on, on the event dispatch thread.
 */
public final class TestResults {

    /**
     * A piece of what the run printed: by a test, or by the run itself when {@code node} is the root.
     */
    public value record Piece(TestNode node, Kind kind, String text) {
    }

    public enum Kind {
        OUT,
        ERROR,

        /**
         * Why a test failed.
         */
        FAILURE,

        /**
         * What the user typed.
         */
        INPUT,

        /**
         * decaf4j's own words.
         */
        NOTE
    }

    /**
     * How much of what tests print is kept: past this, the oldest goes.
     */
    private static final int MAX_CHARS = 4_000_000;

    private final TestNode root;
    private final Map<String, TestNode> nodes = new HashMap<>();
    private final ArrayList<Piece> pieces = new ArrayList<>();
    private int chars;
    private boolean done;

    public TestResults(String name) {
        root = new TestNode(null, new TestEvent.Added("", null, name, true, null, null, null));
        root.own = TestNode.State.RUNNING;
    }

    public TestNode root() {
        return root;
    }

    /**
     * What was printed, in order, but for the oldest of very much.
     */
    public List<Piece> pieces() {
        return pieces;
    }

    /**
     * Whether the runner said it ran everything.
     */
    public boolean isDone() {
        return done;
    }

    /**
     * Takes an event in; returns the piece it printed, or null.
     */
    public Piece apply(TestEvent event) {
        return switch (event) {
            case TestEvent.Hello _ -> null;
            case TestEvent.Added added -> {
                var parent = (added.parent() == null) ? null : nodes.get(added.parent());
                nodes.computeIfAbsent(added.id(), _ -> new TestNode((parent == null) ? root : parent, added));
                yield null;
            }
            case TestEvent.Ready _ -> null;
            case TestEvent.Started(var id) -> {
                var node = nodes.get(id);
                if (node != null) {
                    node.become(TestNode.State.RUNNING);
                }
                yield null;
            }
            case TestEvent.Skipped(var id, var reason) -> skip(nodes.get(id), reason);
            case TestEvent.Finished finished -> finish(nodes.get(finished.id()), finished);
            case TestEvent.Printed(var id, var text, var error) -> {
                var node = (id == null) ? null : nodes.get(id);
                yield print((node == null) ? root : node, error ? Kind.ERROR : Kind.OUT, text);
            }
            case TestEvent.Problem(var text) -> print(root, Kind.FAILURE, text.stripTrailing() + "\n");
            case TestEvent.Done _ -> {
                done = true;
                yield null;
            }
        };
    }

    private Piece skip(TestNode node, String reason) {
        if (node == null) {
            return null;
        }
        node.reason = reason;
        skipAll(node);
        return ((reason == null) || reason.isBlank()) ? null : print(node, Kind.NOTE, node.name() + " skipped: " + reason + "\n");
    }

    /**
     * Skipping a suite skips the tests in it, of which JUnit says nothing.
     */
    private static void skipAll(TestNode node) {
        node.become(TestNode.State.SKIPPED);
        node.children().forEach(TestResults::skipAll);
    }

    private Piece finish(TestNode node, TestEvent.Finished finished) {
        if (node == null) {
            return null;
        }
        // A suite can be said to have failed while its tests, and an after-all method, still fail it again.
        var failedBefore = node.failed();
        node.micros = finished.micros();
        if (failedBefore && (finished.outcome() != TestEvent.Outcome.FAILED)) {
            return null;
        }
        node.failure = finished.failure();
        node.become(switch (finished.outcome()) {
            case PASSED -> TestNode.State.PASSED;
            case FAILED -> TestNode.State.FAILED;
            case ABORTED -> TestNode.State.ABORTED;
        });
        if (node.isSuite() && (finished.outcome() != TestEvent.Outcome.PASSED)) {
            // The tests its set-up kept from running did not run.
            leave(node, TestNode.State.SKIPPED);
        }
        if (finished.failure() == null) {
            return null;
        }
        if (finished.outcome() == TestEvent.Outcome.ABORTED) {
            return print(node, Kind.NOTE, node.name() + " aborted: " + finished.failure().message() + "\n");
        }
        return print(node, Kind.FAILURE, finished.failure().trace());
    }

    private static void leave(TestNode node, TestNode.State state) {
        for (var child : node.children()) {
            if (child.own == TestNode.State.WAITING) {
                child.become(state);
            }
            leave(child, state);
        }
    }

    /**
     * The run ended: the tests that have not are marked stopped.
     */
    public void end() {
        end(root);
        if (root.own == TestNode.State.RUNNING) {
            root.own = done ? TestNode.State.PASSED : TestNode.State.STOPPED;
        }
    }

    private static void end(TestNode node) {
        for (var child : node.children()) {
            if ((child.own == TestNode.State.WAITING) || (child.own == TestNode.State.RUNNING)) {
                child.become(TestNode.State.STOPPED);
            }
            end(child);
        }
    }

    /**
     * Keeps something printed by a test, or, for the root, by the program or decaf4j.
     */
    public Piece print(TestNode node, Kind kind, String text) {
        var piece = new Piece(node, kind, text);
        pieces.add(piece);
        chars += text.length();
        if (chars > MAX_CHARS) {
            var drop = 0;
            while ((drop < pieces.size() - 1) && (chars > MAX_CHARS * 4 / 5)) {
                chars -= pieces.get(drop++).text().length();
            }
            pieces.subList(0, drop).clear();
        }
        return piece;
    }

    /**
     * The tests, and suites as a whole, that failed, in the tree's order.
     */
    public List<TestNode> failures() {
        var found = new ArrayList<TestNode>();
        collectFailures(root, found);
        return found;
    }

    private static void collectFailures(TestNode node, List<TestNode> found) {
        if (node.failed()) {
            found.add(node);
        }
        node.children().forEach(child -> collectFailures(child, found));
    }

    /**
     * What to select to run again only what failed.
     */
    public List<TestSelector> failedSelectors() {
        return failures().stream()
            .map(TestNode::selector)
            .filter(selector -> selector != null)
            .distinct()
            .toList();
    }

    /**
     * The state of each class and method that ran, by {@code app.ShopTest} and {@code app.ShopTest#sells}, for the marks
     * beside them in the editor. Of a method run several times, with other parameters or in subclasses, a failure counts.
     */
    public Map<String, TestNode.State> bySource() {
        var states = new HashMap<String, TestNode.State>();
        addBySource(root, states);
        return states;
    }

    private static void addBySource(TestNode node, Map<String, TestNode.State> states) {
        var state = node.state();
        if ((node.className() != null) && ((state == TestNode.State.PASSED) || (state == TestNode.State.FAILED))) {
            var key = (node.method() == null) ? node.className() : node.className() + "#" + node.method();
            states.merge(key, state, (a, b) -> (a == TestNode.State.FAILED) ? a : b);
        }
        node.children().forEach(child -> addBySource(child, states));
    }

    /**
     * The run in a few words: {@code 2 failed, 5 passed, 1 skipped of 8 tests}.
     */
    public String summary() {
        var parts = new ArrayList<String>();
        var failed = root.count(TestNode.State.FAILED);
        var failedSuites = failures().stream().filter(TestNode::isSuite).count();
        if ((failed > 0) || (failedSuites > 0)) {
            parts.add(failed + " failed" + ((failedSuites > 0) ? " and " + failedSuites + " set-up or clean-up" : ""));
        }
        parts.add(root.count(TestNode.State.PASSED) + " passed");
        var skipped = root.count(TestNode.State.SKIPPED) + root.count(TestNode.State.ABORTED);
        if (skipped > 0) {
            parts.add(skipped + " skipped");
        }
        if (root.count(TestNode.State.STOPPED) > 0) {
            parts.add(root.count(TestNode.State.STOPPED) + " not finished");
        }
        var tests = root.tests();
        return String.join(", ", parts) + " of " + tests + ((tests == 1) ? " test" : " tests");
    }
}
