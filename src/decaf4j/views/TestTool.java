package decaf4j.views;

import decaf4j.analysis.FileAnalysis.RunPoint;
import decaf4j.buildtools.BuildTool;
import decaf4j.controllers.JavaController;
import decaf4j.controllers.RunController;
import decaf4j.debug.Frame;
import decaf4j.models.Pos;
import decaf4j.models.Location;
import decaf4j.navigation.SymbolIndex;
import decaf4j.run.ConsoleLinks;
import decaf4j.run.JavaFiles;
import decaf4j.testing.TestNode;
import decaf4j.testing.TestSelector;
import java.awt.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;

/**
 * JUnit tests in a window: running and debugging the test at the caret, beside a run icon in the gutter, or in a file or
 * folder of the project tree; running the last tests, or those that failed, again; the marks in the gutter of how each
 * test last went; and going from a test's result to its source.
 */
final class TestTool implements TestView.Actions {

    /**
     * A file that has tests, where javac has not analysed it: it names JUnit and has a test annotation or a test case.
     */
    private static final Pattern JUNIT = Pattern.compile("\\borg\\.junit\\b|\\bjunit\\.framework\\b");

    private final IdeFrame frame;

    /**
     * How the classes and methods tested in this window last went, by {@code TestResults.bySource}'s names.
     */
    private final Map<String, TestNode.State> states = new HashMap<>();
    private RunController.Run last;

    TestTool(IdeFrame frame) {
        this.frame = frame;
    }

    private RunController runs() {
        return frame.runController();
    }

    /**
     * Shows run icons in a tab's gutter, once javac has analysed its file.
     */
    void attach(EditorTab tab) {
        tab.gutter().onRunClick((mark, point) -> showMenu(tab, mark.point(), point));
        tab.setTestStates(states);
    }

    private void showMenu(EditorTab tab, RunPoint what, Point point) {
        var menu = new JPopupMenu();
        addItems(menu, tab, what);
        menu.show(tab.gutter(), point.x, point.y);
    }

    /**
     * The menu's items that run and debug something in a tab's file.
     */
    void addItems(JPopupMenu menu, EditorTab tab, RunPoint what) {
        var name = nameOf(tab, what);
        var run = new JMenuItem("Run '" + name + "'", Icons.RUN);
        run.addActionListener(_ -> start(tab, what, false));
        menu.add(run);
        var debug = new JMenuItem("Debug '" + name + "'", Icons.DEBUG);
        debug.addActionListener(_ -> start(tab, what, true));
        menu.add(debug);
    }

    private static String nameOf(EditorTab tab, RunPoint what) {
        return (what.kind() == RunPoint.Kind.MAIN) ? tab.path().getFileName().toString().replaceFirst("\\.java$", "") + ".main()" :
            selectorOf(what).label();
    }

    private static TestSelector selectorOf(RunPoint what) {
        return (what.method() == null) ?
            new TestSelector.Type(what.className()) :
            new TestSelector.Method(what.className(), what.method(), what.parameters());
    }

    private void start(EditorTab tab, RunPoint what, boolean debug) {
        if (!frame.isRunnable(tab)) {
            return;
        }
        frame.saveModifiedTabs();
        if (what.kind() != RunPoint.Kind.MAIN) {
            runs().runTests(tab.path(), List.of(selectorOf(what)), debug);
        } else if (debug) {
            runs().debugFile(tab.path());
        } else {
            runs().runFile(tab.path());
        }
    }

    /**
     * What Run Current File runs in a tab: the test or the {@code main} method at the caret, else the file's first class
     * of tests when it has no {@code main} method; null for the file as it is.
     */
    RunPoint runPoint(EditorTab tab) {
        var analysis = tab.lastAnalysis();
        if (analysis == null) {
            return null;
        }
        var here = analysis.runPointAt(tab.editor().caret());
        if (here != null) {
            return here;
        }
        var points = analysis.runPoints();
        if (points.isEmpty() || points.stream().anyMatch(point -> point.kind() == RunPoint.Kind.MAIN)) {
            return null;
        }
        return points.getFirst();
    }

    /**
     * Runs or debugs what is at the caret of a tab, a test or a program, having javac analyse a file that names JUnit first
     * when it has not since it changed.
     */
    void runAtCaret(EditorTab tab, boolean debug) {
        if (!frame.isRunnable(tab)) {
            return;
        }
        if ((tab.currentAnalysis() != null) || !JUNIT.matcher(tab.document().text()).find()) {
            startAtCaret(tab, debug);
            return;
        }
        var version = tab.document().version();
        frame.analyze(tab, result -> SwingUtilities.invokeLater(() -> {
            if (result instanceof JavaController.Analysed(_, _, var analysis) && (tab.document().version() == version)) {
                tab.setAnalysis(analysis, version);
            }
            startAtCaret(tab, debug);
        }));
    }

    private void startAtCaret(EditorTab tab, boolean debug) {
        var what = runPoint(tab);
        if (what != null) {
            start(tab, what, debug);
            return;
        }
        frame.saveModifiedTabs();
        var tests = (tab.lastAnalysis() == null) && JUNIT.matcher(tab.document().text()).find();
        if (tests) {
            runs().runTests(tab.path(), List.of(), debug);
        } else if (debug) {
            runs().debugFile(tab.path());
        } else {
            runs().runFile(tab.path());
        }
    }

    /**
     * Adds to a menu of the project tree what runs a file, or the tests in a folder.
     */
    void addItems(JPopupMenu menu, Path root, Path path) {
        var folder = Files.isDirectory(path);
        if ((!folder && !path.getFileName().toString().endsWith(".java")) || (folder && !mayHoldTests(root, path))) {
            return;
        }
        var module = moduleOf(root, path);
        var tests = folder || (JavaFiles.testSourceSet(module, path) != null);
        var shown = path.getFileName().toString().replaceFirst("\\.java$", "");
        var name = folder ? "Tests in '" + shown + "'" : "'" + shown + "'";
        for (var debug : List.of(false, true)) {
            var item = new JMenuItem((debug ? "Debug " : "Run ") + name, debug ? Icons.DEBUG : Icons.RUN);
            item.addActionListener(_ -> {
                frame.saveModifiedTabs();
                if (tests) {
                    runs().runTests(path, List.of(), debug);
                } else if (debug) {
                    runs().debugFile(path);
                } else {
                    runs().runFile(path);
                }
            });
            menu.add(item);
        }
    }

    private static Path moduleOf(Path root, Path path) {
        var module = JavaFiles.module(root, Files.isDirectory(path) ? path.resolve("any") : path);
        return (module == null) ? root : module;
    }

    /**
     * Whether a folder may have tests: it is among a module's test sources, or has some under it; in a project without a
     * build, its path speaks of tests.
     */
    private static boolean mayHoldTests(Path root, Path folder) {
        if ((JavaFiles.testSourceSet(moduleOf(root, folder), folder) != null) || Files.isDirectory(folder.resolve("src/test"))) {
            return true;
        }
        return Files.isDirectory(folder.resolve("test")) && ((BuildTool.of(folder) != null) || folder.equals(root));
    }

    /**
     * A run started or went on: the last one of tests is what Rerun Tests runs.
     */
    void started(RunController.Run run) {
        if (run.tests() != null) {
            last = run;
        }
    }

    /**
     * A run of tests ended: marks its tests in the editors, and says how it went.
     */
    void finished(RunController.Run run) {
        var fresh = run.tests().bySource();
        if (run.isWhole()) {
            // Tests renamed or deleted since have no result any more.
            for (var name : fresh.keySet()) {
                states.keySet().removeIf(known -> known.startsWith(name + "#"));
            }
        }
        states.putAll(fresh);
        for (var name : fresh.keySet()) {
            // A class of which some tests ran still has the failures of the others.
            if (states.entrySet().stream().anyMatch(each -> (each.getValue() == TestNode.State.FAILED) && isIn(each.getKey(), name))) {
                states.put(name, TestNode.State.FAILED);
            }
        }
        frame.editorTabs().forEach(tab -> tab.setTestStates(states));
        if (run.tests().root().tests() > 0) {
            frame.showMessage(run.configuration().name() + ": " + run.tests().summary());
        } else {
            frame.showMessage("No tests ran: the run panel says why");
        }
    }

    /**
     * Whether a method or nested class is in a class.
     */
    private static boolean isIn(String inner, String type) {
        return inner.startsWith(type + "#") || inner.startsWith(type + "$");
    }

    /**
     * Forgets the marks, as another project is opened.
     */
    void clear() {
        states.clear();
        last = null;
    }

    void rerunLast() {
        if (last == null) {
            frame.showMessage("No tests have run yet");
            return;
        }
        frame.saveModifiedTabs();
        if (last.isRunning()) {
            runs().stop(last);
        }
        if (last.isDebug()) {
            runs().debug(last.configuration());
        } else {
            runs().run(last.configuration());
        }
    }

    void rerunLastFailed() {
        if ((last == null) || last.isRunning() || last.tests().failures().isEmpty()) {
            frame.showMessage("No tests failed in the last run");
            return;
        }
        rerunFailed(last);
    }

    /**
     * The last run of tests, or null.
     */
    RunController.Run last() {
        return last;
    }

    @Override
    public void rerunFailed(RunController.Run run) {
        frame.saveModifiedTabs();
        runs().rerunFailed(run);
    }

    @Override
    public void runTests(RunController.Run run, List<TestSelector> selectors, boolean debug) {
        frame.saveModifiedTabs();
        // The class the test is in rather than the folder the run was of, so its configuration can run it alone.
        var root = runs().root();
        var file = JavaFiles.resolve(root, run.configuration().file());
        if (selectors.getFirst() instanceof TestSelector.Method(var className, _, _)) {
            var source = sourceOf(className);
            file = (source == null) ? file : source;
        } else if (selectors.getFirst() instanceof TestSelector.Type(var className)) {
            var source = sourceOf(className);
            file = (source == null) ? file : source;
        }
        runs().runTests(file, selectors, debug);
    }

    private Path sourceOf(String className) {
        var path = className.replaceFirst("\\$.*", "").replace('.', '/') + ".java";
        return frame.sourceOf(new Frame(0, className, "", path, 1));
    }

    /**
     * Shows a test in the editor: the line of it that failed when one did, else where it is declared.
     */
    @Override
    public void showTest(RunController.Run run, TestNode test) {
        if (test.className() == null) {
            return;
        }
        var file = sourceOf(test.className());
        if (file == null) {
            frame.showMessage("No source found for " + test.className());
            return;
        }
        var failed = failedLine(test);
        if (failed > 0) {
            frame.show(new Location(file, new Pos(failed - 1, 0)));
            return;
        }
        var simple = test.className().substring(Math.max(test.className().lastIndexOf('.'), test.className().lastIndexOf('$')) + 1);
        var method = (test.method() == null) ? null : test.method().replaceFirst("\\[.*", "");
        var type = find(simple, file, new Pos(0, 0));
        var place = (method == null) ? type : find(method, file, (type == null) ? new Pos(0, 0) : type);
        var target = (place != null) ? place : type;
        frame.show(new Location(file, (target == null) ? new Pos(0, 0) : target));
    }

    /**
     * Where a name is first declared in a file after a position, by the symbol index, or null.
     */
    private Pos find(String name, Path file, Pos after) {
        return frame.symbolIndex().lookup(name).stream()
            .filter(symbol -> symbol.file().equals(file))
            .map(TestTool::position)
            .filter(pos -> pos.compareTo(after) >= 0)
            .min(Pos::compareTo)
            .orElse(null);
    }

    private static Pos position(SymbolIndex.Symbol symbol) {
        return new Pos(symbol.line(), symbol.column());
    }

    /**
     * The line of a test's own class its failure passed through first, counted from 1; 0 when it passed through none.
     */
    static int failedLine(TestNode test) {
        if (test.failure() == null) {
            return 0;
        }
        for (var line : test.failure().trace().lines().toList()) {
            for (var link : ConsoleLinks.find(line)) {
                if ((link.target() instanceof ConsoleLinks.ClassLine(var className, _, var number)) &&
                    (className.equals(test.className()) || className.startsWith(test.className() + "$"))) {
                    return number;
                }
            }
        }
        return 0;
    }
}
