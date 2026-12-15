package decaf4j.views;

import decaf4j.git.ChangedFile;
import decaf4j.git.Commit;
import decaf4j.git.ResetMode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JComboBox;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;

/**
 * The commit history: of the current branch, of all branches, or of one file. A commit's menu shows its changes,
 * checks it out, branches from it, cherry-picks, reverts or resets to it; selecting several consecutive commits
 * squashes them into one.
 */
final class LogView extends GitTab {

    private static final int MAX_COMMITS = 1000;
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final GitActions actions;
    private final String path;
    private final JComboBox<String> scope = new JComboBox<>(new String[] {"Current branch", "All branches"});
    private final RowTable<Commit> table = new RowTable<>(List.of(
        new RowTable.Column<>("Subject", LogView::subject, 0),
        new RowTable.Column<>("Author", Commit::author, 160),
        new RowTable.Column<>("Date", commit -> DATE.format(commit.time()), 130),
        new RowTable.Column<>("Commit", Commit::shortId, 80)
    ));

    /**
     * A log of the whole repository, or of one file when {@code path} is not null.
     */
    LogView(GitActions actions, String path) {
        this.actions = actions;
        this.path = path;
        scope.setMaximumSize(scope.getPreferredSize());
        scope.addActionListener(_ -> reload());
        table.onActivate(this::open);
        table.activateAlsoOn(RevisionChangesView.SHOW_DIFF);
        table.onMenu(this::menu);
        layOut(
            table,
            scope,
            DiffFrame.button("Refresh", "Read the history again", this::reload),
            DiffFrame.button("Show Changes", "The files the selected commit changed", () -> withSelected(this::open)),
            DiffFrame.button("Squash…", "Join the selected consecutive commits into one", () -> actions.squash(table.selectedAll()))
        );
    }

    @Override
    void reload() {
        var revisions = (scope.getSelectedIndex() == 1) ? List.of("--all") : List.<String>of();
        actions.controller().read(this, repo -> repo.log(revisions, MAX_COMMITS, path), table::setRows);
    }

    private void open(Commit commit) {
        if (path == null) {
            actions.showCommit(commit);
            return;
        }
        var parent = commit.parents().isEmpty() ? null : commit.parents().getFirst();
        var file = new ChangedFile('M', path, null);
        actions.showFileDiff(file, parent, commit.id(), (parent == null) ? "Empty" : "Parent", commit.shortId());
    }

    private JPopupMenu menu() {
        var selected = table.selectedAll();
        var commit = selected.getFirst();
        var menu = new JPopupMenu();
        if (selected.size() > 1) {
            menu.add(item("Squash " + selected.size() + " Commits…", () -> actions.squash(selected)));
            return menu;
        }
        menu.add(item("Show Changes", () -> open(commit)));
        menu.addSeparator();
        menu.add(item("Checkout Commit…", () -> actions.checkoutCommit(commit)));
        menu.add(item("New Branch from Here…", () -> actions.newBranch(commit.id())));
        menu.add(item("New Worktree from Here…", () -> actions.newWorktree(null, commit.id())));
        menu.addSeparator();
        menu.add(item("Cherry-pick", () -> actions.cherryPick(commit)));
        menu.add(item("Revert…", () -> actions.revert(commit)));
        var reset = new JMenu("Reset Current Branch to Here");
        reset.add(item("Soft: keep changes staged", () -> actions.reset(commit, ResetMode.SOFT)));
        reset.add(item("Mixed: keep changes in files", () -> actions.reset(commit, ResetMode.MIXED)));
        reset.add(item("Hard: discard changes…", () -> actions.reset(commit, ResetMode.HARD)));
        menu.add(reset);
        return menu;
    }

    private void withSelected(Consumer<Commit> action) {
        var commit = table.selected();
        if (commit != null) {
            action.accept(commit);
        }
    }

    private static String subject(Commit commit) {
        return commit.refs().isEmpty() ? commit.subject() : "[" + String.join(", ", commit.refs()) + "]  " + commit.subject();
    }

    static JMenuItem item(String text, Runnable action) {
        var item = new JMenuItem(text);
        item.addActionListener(_ -> action.run());
        return item;
    }
}
