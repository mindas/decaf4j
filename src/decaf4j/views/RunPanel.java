package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.controllers.RunController;
import decaf4j.debug.Pause;
import decaf4j.testing.TestResults;
import java.awt.BorderLayout;
import java.awt.Component;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingConstants;

/**
 * The run tool window at the bottom of the main window: a tab per run, a console for a run, the results for a run of
 * tests, and a debugger (with the console or the results inside) for a debugged one. A new run of a configuration whose
 * last run in the same mode has ended reuses its tab, as a rerun does; closing a tab stops its run.
 */
final class RunPanel extends JPanel {

    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel empty = new JLabel("", SwingConstants.CENTER);
    private final Map<RunController.Run, Component> views = new HashMap<>();
    private final ConsoleView.Actions actions;
    private final DebugView.Debugger debugger;
    private final TestView.Actions testActions;

    RunPanel(ConsoleView.Actions actions, DebugView.Debugger debugger, TestView.Actions testActions) {
        super(new BorderLayout());
        this.testActions = testActions;
        this.actions = actions;
        this.debugger = debugger;
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSABLE, true);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSE_CALLBACK, (IntConsumer) this::closeTab);
        var nothing = "Nothing has run yet: Run › Run Current File";
        Keymap.follow(empty, () -> empty.setText(Keymap.withKey(nothing, IdeAction.RUN_CURRENT_FILE)));
        add(empty, BorderLayout.CENTER);
    }

    /**
     * Shows a run that just started, in the tab of its configuration's last run in the same mode when that has ended,
     * else in a new tab, and selects the tab.
     */
    void started(RunController.Run run) {
        Component view = null;
        for (var i = 0; i < tabs.getTabCount(); i++) {
            var each = tabs.getComponentAt(i);
            var previous = runOf(each);
            var sameKind = ((each instanceof DebugView) == run.isDebug()) && ((testViewOf(each) != null) == (run.tests() != null));
            var sameConfiguration = (previous != null) && previous.configuration().name().equals(run.configuration().name());
            if (sameConfiguration && sameKind && !previous.isRunning()) {
                view = each;
                views.remove(previous);
                break;
            }
        }
        if (view == null) {
            view = newView(run);
            if (tabs.getTabCount() == 0) {
                remove(empty);
                add(tabs, BorderLayout.CENTER);
                revalidate();
            }
            tabs.addTab("", view);
        }
        switch (view) {
            case DebugView debug -> debug.attach(run);
            case ConsoleView console -> console.attach(run);
            case TestView tests -> tests.attach(run);
            default -> throw new IllegalStateException("A run tab holds a console or a debugger");
        }
        views.put(run, view);
        var index = tabs.indexOfComponent(view);
        tabs.setTitleAt(index, title(run));
        tabs.setIconAt(index, Icons.RUN);
        tabs.setSelectedIndex(index);
    }

    void output(RunController.Run run, String text, RunController.Output kind) {
        var console = consoleOf(views.get(run));
        if (console != null) {
            console.append(text, kind);
        }
    }

    private Component newView(RunController.Run run) {
        var tests = (run.tests() == null) ? null : new TestView(actions, testActions, run.isDebug());
        if (run.isDebug()) {
            return new DebugView(actions, debugger, tests);
        }
        return (tests == null) ? new ConsoleView(actions) : tests;
    }

    /**
     * A run of tests went on.
     */
    void tested(RunController.Run run, List<TestResults.Piece> printed) {
        var tests = testViewOf(views.get(run));
        if (tests != null) {
            tests.tested(printed);
        }
    }

    /**
     * The results on screen, a debugged run's included, or null.
     */
    TestView selectedTestView() {
        return testViewOf(tabs.getSelectedComponent());
    }

    private static TestView testViewOf(Component view) {
        return switch (view) {
            case DebugView debug -> debug.tests();
            case TestView tests -> tests;
            case null, default -> null;
        };
    }

    void paused(RunController.Run run, Pause pause) {
        if (views.get(run) instanceof DebugView debug) {
            debug.paused(pause);
            mark(run, Icons.PAUSE);
            tabs.setSelectedComponent(debug);
        }
    }

    void resumed(RunController.Run run) {
        if (views.get(run) instanceof DebugView debug) {
            debug.resumed();
            mark(run, Icons.RUN);
        }
    }

    void finished(RunController.Run run) {
        var view = views.get(run);
        switch (view) {
            case DebugView debug -> debug.finished();
            case ConsoleView console -> console.finished();
            case TestView tests -> tests.finished();
            case null, default -> {
                return;
            }
        }
        mark(run, (run.tests() == null) ? null : TestView.iconOf(run.tests().root().state()));
    }

    /**
     * The debugger of a run, or null when it has none on screen.
     */
    DebugView debugViewOf(RunController.Run run) {
        return (views.get(run) instanceof DebugView debug) ? debug : null;
    }

    /**
     * The console on screen, a debugged run's included, or null when nothing has run.
     */
    ConsoleView selectedConsole() {
        return consoleOf(tabs.getSelectedComponent());
    }

    /**
     * The debugger on screen, or null when the tab on screen is not a debugged run's.
     */
    DebugView selectedDebugView() {
        return (tabs.getSelectedComponent() instanceof DebugView debug) ? debug : null;
    }

    /**
     * The run in the tab on screen, or null.
     */
    RunController.Run selectedRun() {
        return runOf(tabs.getSelectedComponent());
    }

    /**
     * The title of the tab on screen, for tests.
     */
    String selectedTitle() {
        var index = tabs.getSelectedIndex();
        return (index < 0) ? null : tabs.getTitleAt(index);
    }

    /**
     * The icon of the tab on screen, for tests: the run icon while the program runs, the pause icon while it is paused
     * in the debugger, and, once it has finished, none, or how the tests went.
     */
    Icon selectedIcon() {
        var index = tabs.getSelectedIndex();
        return (index < 0) ? null : tabs.getIconAt(index);
    }

    int consoleCount() {
        return tabs.getTabCount();
    }

    /**
     * Marks a run's tab with an icon saying how it stands, or with none.
     */
    private void mark(RunController.Run run, Icon icon) {
        var index = tabs.indexOfComponent(views.get(run));
        if (index >= 0) {
            tabs.setIconAt(index, icon);
        }
    }

    private static String title(RunController.Run run) {
        return run.isDebug() ? "Debug " + run.configuration().name() : run.configuration().name();
    }

    private static ConsoleView consoleOf(Component view) {
        return switch (view) {
            case DebugView debug -> debug.console();
            case ConsoleView console -> console;
            case TestView tests -> tests.console();
            case null, default -> null;
        };
    }

    private static RunController.Run runOf(Component view) {
        return switch (view) {
            case DebugView debug -> debug.run();
            case ConsoleView console -> console.run();
            case TestView tests -> tests.run();
            case null, default -> null;
        };
    }

    private void closeTab(int index) {
        var run = runOf(tabs.getComponentAt(index));
        if (run != null) {
            if (run.isRunning()) {
                actions.stop(run);
            }
            views.remove(run);
        }
        tabs.removeTabAt(index);
        if (tabs.getTabCount() == 0) {
            remove(tabs);
            add(empty, BorderLayout.CENTER);
            revalidate();
            repaint();
        }
    }
}
