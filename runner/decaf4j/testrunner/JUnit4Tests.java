package decaf4j.testrunner;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.manipulation.Filter;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

/**
 * Runs JUnit 3 and 4 tests with JUnit 4's own runner. JUnit 4 has no ids, so the tests are numbered, and one it speaks of
 * is found by its description; tests with equal descriptions are taken in the order they come.
 */
final class JUnit4Tests extends RunListener {

    private final Reporter reporter;
    private final Map<Description, Deque<String>> waiting = new HashMap<>();
    private final Map<Description, String> running = new HashMap<>();
    private final Map<String, String> parents = new HashMap<>();

    /**
     * The ids of the suites, by their descriptions, for failures of a class as a whole.
     */
    private final Map<Description, String> suites = new HashMap<>();
    private final Map<Description, Throwable> failed = new HashMap<>();
    private final Map<Description, Throwable> assumed = new HashMap<>();
    private int ids;

    JUnit4Tests(Reporter reporter) {
        this.reporter = reporter;
    }

    /**
     * Runs the classes and methods asked for, those that are JUnit 3 or 4 tests only with {@code onlyJUnit4}, as another
     * runner has the others.
     */
    void run(Selection selection, boolean onlyJUnit4) throws Exception {
        Set<Class<?>> classes = new LinkedHashSet<>();
        Set<Class<?>> whole = new LinkedHashSet<>();
        for (Class<?> type : selection.classes) {
            if (!onlyJUnit4 || Selection.isJUnit4(type)) {
                whole.add(type);
            }
        }
        whole.addAll(selection.scanForJUnit4());
        classes.addAll(whole);
        List<Selection.MethodChoice> methods = new ArrayList<>();
        for (Selection.MethodChoice choice : selection.methods) {
            if (!onlyJUnit4 || Selection.isJUnit4(choice.type)) {
                methods.add(choice);
                classes.add(choice.type);
            }
        }
        if (classes.isEmpty()) {
            return;
        }
        Request request = Request.classes(classes.toArray(new Class<?>[0]));
        if (!methods.isEmpty()) {
            request = request.filterWith(new Chosen(whole, methods));
        }
        JUnitCore core = new JUnitCore();
        core.addListener(this);
        core.run(request);
    }

    /**
     * Lets through the tests of the classes run whole, and the methods chosen.
     */
    private static final class Chosen extends Filter {

        private final Set<String> whole = new LinkedHashSet<>();
        private final List<Selection.MethodChoice> methods;

        private Chosen(Set<Class<?>> whole, List<Selection.MethodChoice> methods) {
            for (Class<?> each : whole) {
                this.whole.add(each.getName());
            }
            this.methods = methods;
        }

        @Override
        public boolean shouldRun(Description description) {
            if (description.isTest()) {
                return isChosen(description);
            }
            for (Description child : description.getChildren()) {
                if (shouldRun(child)) {
                    return true;
                }
            }
            return false;
        }

        private boolean isChosen(Description description) {
            if (whole.contains(description.getClassName())) {
                return true;
            }
            String name = description.getMethodName();
            if (name == null) {
                return false;
            }
            for (Selection.MethodChoice choice : methods) {
                boolean named = name.equals(choice.name) || name.startsWith(choice.name + "[");
                if (named && choice.type.getName().equals(description.getClassName())) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public String describe() {
            return "the tests chosen in decaf4j";
        }
    }

    @Override
    public synchronized void testRunStarted(Description root) {
        for (Description child : root.getChildren()) {
            add(child, null);
        }
        reporter.send("ready");
    }

    private void add(Description description, String parent) {
        String id = "junit4:" + (++ids);
        if (parent != null) {
            parents.put(id, parent);
        }
        boolean test = description.isTest();
        String method = description.getMethodName();
        String name = description.getDisplayName();
        if (test && (method != null)) {
            name = method;
        } else if (!test && name.equals(description.getClassName())) {
            name = name.substring(name.lastIndexOf('.') + 1);
        }
        // A parameterized class's groups are named by their parameters, in brackets: not classes.
        String type = description.getClassName();
        boolean group = !test && ((type == null) || type.startsWith("["));
        reporter.send(
            "add",
            "id", id,
            "parent", parent,
            "name", name,
            "kind", test ? "test" : "suite",
            "class", group ? null : type,
            "method", test ? method : null
        );
        if (test) {
            waiting.computeIfAbsent(description, any -> new ArrayDeque<>()).add(id);
            return;
        }
        suites.put(description, id);
        for (Description child : description.getChildren()) {
            add(child, id);
        }
    }

    /**
     * The id of a test that starts, or is ignored; one JUnit did not announce, as some runners do not, is added now.
     */
    private String take(Description description) {
        Deque<String> known = waiting.get(description);
        if ((known == null) || known.isEmpty()) {
            String parent = null;
            for (Map.Entry<Description, String> suite : suites.entrySet()) {
                if (String.valueOf(suite.getKey().getDisplayName()).equals(description.getClassName())) {
                    parent = suite.getValue();
                }
            }
            add(description, parent);
            known = waiting.get(description);
        }
        return (known == null) ? suites.get(description) : known.poll();
    }

    @Override
    public synchronized void testStarted(Description description) {
        String id = take(description);
        running.put(description, id);
        reporter.started(id);
    }

    @Override
    public synchronized void testFailure(Failure failure) {
        if (running.containsKey(failure.getDescription())) {
            failed.put(failure.getDescription(), failure.getException());
            return;
        }
        // Outside any test, as in @BeforeClass: the class failed.
        String suite = suites.get(failure.getDescription());
        String id = (suite == null) ? take(failure.getDescription()) : suite;
        reporter.finished(id, parents.get(id), "failed", failure.getException(), false);
    }

    @Override
    public synchronized void testAssumptionFailure(Failure failure) {
        if (running.containsKey(failure.getDescription())) {
            assumed.put(failure.getDescription(), failure.getException());
            return;
        }
        String suite = suites.get(failure.getDescription());
        if (suite != null) {
            reporter.finished(suite, parents.get(suite), "aborted", failure.getException(), false);
        }
    }

    @Override
    public synchronized void testFinished(Description description) {
        String id = running.remove(description);
        if (id == null) {
            return;
        }
        Throwable failure = failed.remove(description);
        Throwable assumption = assumed.remove(description);
        if (failure != null) {
            reporter.finished(id, parents.get(id), "failed", failure, true);
        } else if (assumption != null) {
            reporter.finished(id, parents.get(id), "aborted", assumption, true);
        } else {
            reporter.finished(id, parents.get(id), "passed", null, true);
        }
    }

    @Override
    public synchronized void testIgnored(Description description) {
        String id = description.isTest() ? take(description) : suites.get(description);
        if (id != null) {
            reporter.skipped(id, null);
        }
    }
}
