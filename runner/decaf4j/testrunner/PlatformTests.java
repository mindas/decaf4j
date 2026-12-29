package decaf4j.testrunner;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.reporting.ReportEntry;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Runs tests with the JUnit Platform, which JUnit 5 and later, and other engines on the classpath, run on.
 */
final class PlatformTests implements TestExecutionListener {

    private final Reporter reporter;

    /**
     * Whether the classes that are JUnit 3 or 4 tests are run by {@link JUnit4Tests}, as no engine here runs them.
     */
    private final boolean withoutJUnit4;

    PlatformTests(Reporter reporter, boolean withoutJUnit4) {
        this.reporter = reporter;
        this.withoutJUnit4 = withoutJUnit4;
    }

    void run(Selection selection) {
        List<DiscoverySelector> selectors = new ArrayList<>();
        for (Class<?> type : selection.classes) {
            if (!withoutJUnit4 || !Selection.isJUnit4(type)) {
                selectors.add(DiscoverySelectors.selectClass(type));
            }
        }
        for (Selection.MethodChoice choice : selection.methods) {
            if (withoutJUnit4 && Selection.isJUnit4(choice.type)) {
                continue;
            }
            List<Method> methods = choice.methods();
            if (methods.isEmpty()) {
                selection.problems.add("No method " + choice.name + " in " + choice.type.getName());
            }
            for (Method method : methods) {
                selectors.add(DiscoverySelectors.selectMethod(choice.type, method));
            }
        }
        for (String id : selection.ids) {
            selectors.add(DiscoverySelectors.selectUniqueId(id));
        }
        if (selection.packages.isEmpty()) {
            Set<Path> roots = new LinkedHashSet<>();
            for (Path root : selection.roots) {
                if (Files.isDirectory(root)) {
                    roots.add(root);
                }
            }
            if (!roots.isEmpty()) {
                selectors.addAll(DiscoverySelectors.selectClasspathRoots(roots));
            }
        }
        for (String name : selection.packages) {
            selectors.add(DiscoverySelectors.selectPackage(name));
        }
        if (!selectors.isEmpty()) {
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request().selectors(selectors).build(), this);
        }
    }

    @Override
    public void testPlanExecutionStarted(TestPlan plan) {
        for (TestIdentifier root : plan.getRoots()) {
            // An engine with nothing to run is left out; the others' tests go right under the run.
            if (!plan.getChildren(root).isEmpty()) {
                addBelow(plan, root);
            }
        }
        reporter.send("ready");
    }

    private void addBelow(TestPlan plan, TestIdentifier parent) {
        for (TestIdentifier child : plan.getChildren(parent)) {
            add(child);
            addBelow(plan, child);
        }
    }

    private void add(TestIdentifier test) {
        String type = null;
        String method = null;
        String parameters = null;
        TestSource source = test.getSource().orElse(null);
        if (source instanceof MethodSource) {
            type = ((MethodSource) source).getClassName();
            method = ((MethodSource) source).getMethodName();
            parameters = ((MethodSource) source).getMethodParameterTypes();
        } else if (source instanceof ClassSource) {
            type = ((ClassSource) source).getClassName();
        }
        reporter.send(
            "add",
            "id", test.getUniqueId(),
            "parent", parentOf(test),
            "name", test.getDisplayName(),
            "kind", test.isTest() ? "test" : "suite",
            "class", type,
            "method", method,
            "parameters", (method == null) ? null : ((parameters == null) ? "" : parameters)
        );
    }

    /**
     * The id of what a test is under, or null for one right under its engine.
     */
    private static String parentOf(TestIdentifier test) {
        String parent = test.getParentId().orElse(null);
        return ((parent == null) || isEngine(parent)) ? null : parent;
    }

    private static boolean isEngine(String id) {
        return id.startsWith("[engine:") && (id.indexOf("]/[") < 0);
    }

    @Override
    public void dynamicTestRegistered(TestIdentifier test) {
        add(test);
    }

    @Override
    public void executionSkipped(TestIdentifier test, String reason) {
        reporter.skipped(test.getUniqueId(), reason);
    }

    @Override
    public void executionStarted(TestIdentifier test) {
        reporter.started(test.getUniqueId());
    }

    @Override
    public void executionFinished(TestIdentifier test, TestExecutionResult result) {
        String status;
        switch (result.getStatus()) {
            case SUCCESSFUL:
                status = "passed";
                break;
            case ABORTED:
                status = "aborted";
                break;
            default:
                status = "failed";
                break;
        }
        reporter.finished(test.getUniqueId(), test.getParentId().orElse(null), status, result.getThrowable().orElse(null), test.isTest());
    }

    @Override
    public void reportingEntryPublished(TestIdentifier test, ReportEntry entry) {
        for (Map.Entry<String, String> each : entry.getKeyValuePairs().entrySet()) {
            reporter.send("out", "id", test.getUniqueId(), "text", each.getKey() + " = " + each.getValue() + "\n");
        }
    }
}
