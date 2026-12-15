package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.controllers.DatabaseController.Run;
import decaf4j.database.Outcome;
import decaf4j.database.QueryPlan;
import decaf4j.database.QueryResult;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextPane;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;

/**
 * The bottom panel that shows what statements came to, as IntelliJ IDEA's database Services tool window does: an
 * Output tab logging each statement run, with how long it took and what it gave or why it failed, then a tab for each
 * result ({@link ResultGrid}) and each plan ({@link PlanView}). A run's tabs take the place of the last run's tabs from
 * the same console, unless the user pinned them.
 */
final class ResultsPanel extends JPanel {

    /**
     * What a tab holds, kept on the tab's component: the console that asked for it, and whether it is pinned.
     */
    private static final String SOURCE = "decaf4j.results.source";
    private static final String PINNED = "decaf4j.results.pinned";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    /**
     * How long the log grows before its oldest half is let go.
     */
    private static final int LOG_LIMIT = 400_000;

    private final ResultGrid.Actions actions;
    private final JTabbedPane tabs = new JTabbedPane(JTabbedPane.TOP);
    private final JTextPane log = new JTextPane();
    private final SimpleAttributeSet plain = new SimpleAttributeSet();
    private final SimpleAttributeSet faint = new SimpleAttributeSet();
    private final SimpleAttributeSet failure = new SimpleAttributeSet();

    /**
     * The tabs of the run now going, so its later results go beside its first.
     */
    private long currentRun = -1;
    private final List<Component> runTabs = new ArrayList<>();

    ResultsPanel(ResultGrid.Actions actions, Runnable hide) {
        super(new BorderLayout());
        this.actions = actions;
        log.setEditable(false);
        Theme.followEditorFont(log);
        Theme.follow(log, () -> {
            StyleConstants.setForeground(faint, Theme.hint());
            StyleConstants.setForeground(failure, Theme.problem());
        });
        var logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createEmptyBorder());
        var output = new JPanel(new BorderLayout());
        var logBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        var clear = new JButton("Clear");
        clear.setFocusable(false);
        clear.addActionListener(_ -> log.setText(""));
        logBar.add(clear);
        output.add(logBar, BorderLayout.NORTH);
        output.add(logScroll, BorderLayout.CENTER);
        tabs.addTab("Output", output);
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSABLE, true);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSE_CALLBACK, (IntConsumer) this::closeTab);
        output.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSABLE, false);
        tabs.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                popup(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                popup(event);
            }
        });
        var hideButton = new JButton(Icons.CLOSE);
        hideButton.setToolTipText("Hide (Shift+Escape)");
        hideButton.setFocusable(false);
        hideButton.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        hideButton.addActionListener(_ -> hide.run());
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT, hideButton);
        add(tabs, BorderLayout.CENTER);
    }

    JTabbedPane tabs() {
        return tabs;
    }

    String logText() {
        return log.getText();
    }

    /**
     * A run starts: the unpinned tabs the last run from the same console left are closed, and the run is logged.
     */
    void started(Run run, String profileName) {
        currentRun = run.id();
        runTabs.clear();
        for (var i = tabs.getTabCount() - 1; i > 0; i--) {
            var component = (JPanel) tabs.getComponentAt(i);
            if (!Boolean.TRUE.equals(component.getClientProperty(PINNED)) &&
                sameSource(component.getClientProperty(SOURCE), run.source())) {
                tabs.removeTabAt(i);
            }
        }
        var what = switch (run.kind()) {
            case EXECUTE -> (run.statements().size() == 1) ? "Running 1 statement" : "Running " + run.statements().size() + " statements";
            case EXPLAIN -> "Explaining";
            case EXPLAIN_ANALYZE -> "Explaining and running (EXPLAIN ANALYZE)";
        };
        append(stamp() + profileName + (run.schema().isBlank() ? "" : "." + run.schema()) + "> " + what + "\n", faint);
    }

    private static boolean sameSource(Object one, Object other) {
        return (one == null) ? (other == null) : one.equals(other);
    }

    /**
     * Logs what a statement came to and, for rows or a plan, opens a tab for them and chooses it; for a failure, chooses
     * the Output tab. Gives the grid opened, or null.
     */
    ResultGrid outcome(Run run, Outcome outcome, ResultGrid.Context context) {
        append(firstLines(outcome.statement()) + "\n", plain);
        switch (outcome) {
            case Outcome.Rows(var result) -> {
                append("  " + rowsText(result) + "\n", faint);
                warnings(result.warnings());
                var grid = new ResultGrid(actions, context, result);
                addTab(context.title(), grid, run);
                return grid;
            }
            case Outcome.Count(_, var count, var elapsed, var warnings) -> {
                var what = (count < 0) ? "done" : count + ((count == 1) ? " row" : " rows") + " affected";
                append("  " + what + " in " + ResultGrid.millis(elapsed) + "\n", faint);
                warnings(warnings);
                tabs.setSelectedIndex(0);
            }
            case Outcome.Explained(_, var plan, var elapsed) -> {
                append("  " + PlanView.summary(plan) + " · " + ResultGrid.millis(elapsed) + "\n", faint);
                addTab(planTitle(plan), new PlanView(plan), run);
            }
            case Outcome.Failure(_, var message, var sqlState, var errorCode, _, var elapsed) -> {
                var code = new StringBuilder();
                if ((sqlState != null) && !sqlState.isBlank()) {
                    code.append(" [").append(sqlState).append("]");
                }
                if (errorCode != 0) {
                    code.append(" (").append(errorCode).append(")");
                }
                append("  " + message.strip() + code + ((elapsed.isZero()) ? "" : " · " + ResultGrid.millis(elapsed)) + "\n", failure);
                tabs.setSelectedIndex(0);
            }
        }
        return null;
    }

    /**
     * Logs a line of the database tool's own, such as a connection opening or a commit.
     */
    void note(String text, boolean failed) {
        append(stamp() + text + "\n", failed ? failure : faint);
    }

    /**
     * Shows a plan in a tab of its own, not tied to a run.
     */
    void showPlan(QueryPlan plan) {
        var view = new PlanView(plan);
        var holder = holder(view, null);
        tabs.addTab(planTitle(plan), holder);
        tabs.setSelectedComponent(holder);
    }

    private static String planTitle(QueryPlan plan) {
        return plan.analyzed() ? "Plan (analyzed)" : "Plan";
    }

    private void warnings(List<String> warnings) {
        for (var warning : warnings) {
            append("  warning: " + warning + "\n", failure);
        }
    }

    static String rowsText(QueryResult result) {
        var count = result.rowCount() + (result.more() ? "+" : "") + ((result.rowCount() == 1) ? " row" : " rows");
        return count + " in " + ResultGrid.millis(result.executed()) + " (fetched in " + ResultGrid.millis(result.fetched()) + ")";
    }

    private void addTab(String title, JPanel content, Run run) {
        var holder = holder(content, run.source());
        if (run.id() != currentRun) {
            currentRun = run.id();
            runTabs.clear();
        }
        // The run's tabs follow one another, after the Output tab and the pinned ones.
        var index = tabs.getTabCount();
        if (!runTabs.isEmpty()) {
            index = tabs.indexOfComponent(runTabs.getLast()) + 1;
        }
        var numbered = title;
        if (!runTabs.isEmpty() || (count(title) > 0)) {
            numbered = title + " " + (count(title) + 1);
        }
        tabs.insertTab(numbered, null, holder, null, index);
        runTabs.add(holder);
        if (runTabs.size() == 1) {
            tabs.setSelectedComponent(holder);
        }
    }

    private int count(String title) {
        var found = 0;
        for (var i = 1; i < tabs.getTabCount(); i++) {
            if (tabs.getTitleAt(i).equals(title) || tabs.getTitleAt(i).startsWith(title + " ")) {
                found++;
            }
        }
        return found;
    }

    private static JPanel holder(JPanel content, Object source) {
        var holder = new JPanel(new BorderLayout());
        holder.add(content, BorderLayout.CENTER);
        holder.putClientProperty(SOURCE, source);
        return holder;
    }

    /**
     * The grids in the panel, for tests and for finding the one a rerun goes to.
     */
    List<ResultGrid> grids() {
        var grids = new ArrayList<ResultGrid>();
        for (var i = 1; i < tabs.getTabCount(); i++) {
            if ((tabs.getComponentAt(i) instanceof JPanel holder) && (holder.getComponent(0) instanceof ResultGrid grid)) {
                grids.add(grid);
            }
        }
        return grids;
    }

    List<PlanView> plans() {
        var plans = new ArrayList<PlanView>();
        for (var i = 1; i < tabs.getTabCount(); i++) {
            if ((tabs.getComponentAt(i) instanceof JPanel holder) && (holder.getComponent(0) instanceof PlanView plan)) {
                plans.add(plan);
            }
        }
        return plans;
    }

    /**
     * The grid in the chosen tab, or null.
     */
    ResultGrid selectedGrid() {
        if ((tabs.getSelectedComponent() instanceof JPanel holder) && (holder.getComponentCount() > 0) &&
            (holder.getComponent(0) instanceof ResultGrid grid)) {
            return grid;
        }
        return null;
    }

    /**
     * Whether any grid has edits not yet submitted.
     */
    boolean hasPendingEdits() {
        return grids().stream().anyMatch(grid -> grid.pendingCount() > 0);
    }

    void setPinned(int index, boolean pinned) {
        if ((index <= 0) || (index >= tabs.getTabCount())) {
            return;
        }
        var holder = (JPanel) tabs.getComponentAt(index);
        holder.putClientProperty(PINNED, pinned);
        var title = tabs.getTitleAt(index).replaceFirst("^📌 ", "");
        tabs.setTitleAt(index, pinned ? "📌 " + title : title);
    }

    boolean isPinned(int index) {
        return (index > 0) && (index < tabs.getTabCount()) &&
            Boolean.TRUE.equals(((JPanel) tabs.getComponentAt(index)).getClientProperty(PINNED));
    }

    private void closeTab(int index) {
        if (index <= 0) {
            return;
        }
        var component = tabs.getComponentAt(index);
        if ((component instanceof JPanel holder) && (holder.getComponent(0) instanceof ResultGrid grid) && (grid.pendingCount() > 0)) {
            var answer = JOptionPane.showConfirmDialog(
                this,
                "This result has " + grid.pendingCount() + " changes not submitted. Close it and forget them?",
                "Close Result",
                JOptionPane.OK_CANCEL_OPTION
            );
            if (answer != JOptionPane.OK_OPTION) {
                return;
            }
        }
        runTabs.remove(component);
        tabs.removeTabAt(index);
    }

    private void popup(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var index = tabs.indexAtLocation(event.getX(), event.getY());
        if (index <= 0) {
            return;
        }
        var menu = new JPopupMenu();
        var pinned = isPinned(index);
        var pin = new JMenuItem(pinned ? "Unpin Tab" : "Pin Tab");
        pin.addActionListener(_ -> setPinned(index, !pinned));
        menu.add(pin);
        var close = new JMenuItem("Close");
        close.addActionListener(_ -> closeTab(index));
        menu.add(close);
        var closeOthers = new JMenuItem("Close Other Results");
        closeOthers.addActionListener(_ -> {
            var keep = tabs.getComponentAt(index);
            for (var i = tabs.getTabCount() - 1; i > 0; i--) {
                if ((tabs.getComponentAt(i) != keep) && !isPinned(i)) {
                    closeTab(i);
                }
            }
        });
        menu.add(closeOthers);
        menu.show(tabs, event.getX(), event.getY());
    }

    private static String stamp() {
        return "[" + LocalTime.now().format(TIME) + "] ";
    }

    /**
     * A statement as logged: its first lines, cut short when it is long.
     */
    static String firstLines(String statement) {
        var lines = statement.strip().lines().limit(4).toList();
        var text = String.join("\n", lines);
        if (text.length() > 600) {
            text = text.substring(0, 600) + "…";
        } else if (statement.strip().lines().count() > 4) {
            text += "\n…";
        }
        return text;
    }

    private void append(String text, SimpleAttributeSet style) {
        var document = log.getStyledDocument();
        try {
            if (document.getLength() > LOG_LIMIT) {
                document.remove(0, document.getLength() / 2);
            }
            document.insertString(document.getLength(), text, style);
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
        log.setCaretPosition(document.getLength());
    }
}
