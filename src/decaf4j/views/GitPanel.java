package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.git.ChangedFile;
import decaf4j.git.Commit;
import decaf4j.git.Status;
import java.awt.BorderLayout;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;

/**
 * The git tool window at the bottom of the main window: changes and commit, history, branches, stashes
 * and pull requests, and, once one is shown, a commit's changed files.
 */
final class GitPanel extends JPanel {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    static final int CHANGES = 0;
    static final int LOG = 1;
    static final int BRANCHES = 2;
    static final int STASHES = 3;
    static final int PULL_REQUESTS = 4;
    static final int COMMIT = 5;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final JTabbedPane tabs = new JTabbedPane();
    private final ChangesView changes;
    private final List<GitTab> dataTabs;
    private final RevisionChangesView commit;

    GitPanel(GitActions actions) {
        super(new BorderLayout());
        changes = new ChangesView(actions);
        commit = new RevisionChangesView(actions);
        dataTabs = List.of(
            new LogView(actions, null),
            new BranchesView(actions),
            new StashesView(actions),
            new PullRequestsView(actions)
        );
        tabs.addTab("Changes", changes);
        tabs.addTab("Log", dataTabs.getFirst());
        tabs.addTab("Branches", dataTabs.get(1));
        tabs.addTab("Stashes", dataTabs.get(2));
        tabs.addTab("Pull Requests", dataTabs.get(3));
        tabs.addChangeListener(_ -> reloadShown());
        add(tabs, BorderLayout.CENTER);
    }

    void select(int tab) {
        tabs.setSelectedIndex(tab);
        if (tab == CHANGES) {
            changes.focusMessage();
        }
        reloadShown();
    }

    /**
     * Shows the files a commit changed in the Commit tab, which is added the first time, with its author, time and
     * message. Select the tab with {@link #select}.
     */
    void showCommit(Commit shown, String message, List<ChangedFile> files) {
        var parent = shown.parents().isEmpty() ? null : shown.parents().getFirst();
        var details = new StringBuilder()
            .append(HTML.escape(shown.author()))
            .append(" &lt;")
            .append(HTML.escape(shown.email()))
            .append("&gt;, ")
            .append(TIME.format(shown.time()));
        var body = message.strip();
        var firstBreak = body.indexOf('\n');
        body = (firstBreak < 0) ? "" : body.substring(firstBreak + 1).strip();
        if (!body.isEmpty()) {
            details.append("<br><br>").append(HTML.escape(body).replace("\n", "<br>"));
        }
        var title = shown.shortId() + " " + shown.subject();
        commit.show(title, details.toString(), files, parent, shown.id(), (parent == null) ? "Empty" : "Parent", shown.shortId());
        if (tabs.indexOfComponent(commit) < 0) {
            tabs.addTab("Commit", commit);
        }
        tabs.setTitleAt(tabs.indexOfComponent(commit), "Commit " + shown.shortId());
    }

    /**
     * The title of the tab on screen, for tests.
     */
    String selectedTitle() {
        var index = tabs.getSelectedIndex();
        return (index < 0) ? null : tabs.getTitleAt(index);
    }

    /**
     * The changes and commit form, for tests.
     */
    ChangesView changesView() {
        return changes;
    }

    /**
     * The Commit tab's contents, for tests.
     */
    RevisionChangesView commitView() {
        return commit;
    }

    void update(Status status) {
        changes.update(status);
        for (var tab : dataTabs) {
            if (tab.followsRepository()) {
                tab.markStale();
            }
        }
        reloadShown();
    }

    /**
     * Reads the tab on screen again if the repository changed since it was last read.
     */
    void reloadShown() {
        if (isShowing() && (tabs.getSelectedComponent() instanceof GitTab tab)) {
            tab.reloadIfStale();
        }
    }
}
