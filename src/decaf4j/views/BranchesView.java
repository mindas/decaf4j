package decaf4j.views;

import decaf4j.git.Branch;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;

/**
 * Local and remote branches with how each stands against its upstream; double-click checks one out.
 */
final class BranchesView extends GitTab {

    private final GitActions actions;
    private final RowTable<Branch> table = new RowTable<>(List.of(
        new RowTable.Column<>("Branch", branch -> (branch.current() ? "● " : "   ") + branch.name(), 260),
        new RowTable.Column<>("Upstream", BranchesView::upstream, 200),
        new RowTable.Column<>("Last commit", Branch::subject, 0),
        new RowTable.Column<>("Worktree", this::worktree, 180)
    ));

    BranchesView(GitActions actions) {
        this.actions = actions;
        table.onActivate(actions::checkout);
        table.onMenu(this::menu);
        layOut(
            table,
            DiffFrame.button("Refresh", "Read the branches again", this::reload),
            DiffFrame.button("Fetch", "Fetch all remotes, pruning deleted branches", actions::fetch),
            DiffFrame.button("New Branch…", "Create a branch at the current commit", () -> actions.newBranch(null)),
            DiffFrame.button("Checkout", "Check out the selected branch", () -> withSelected(actions::checkout)),
            DiffFrame.button("Merge into Current…", "Merge the selected branch into the current one", () -> withSelected(actions::merge)),
            DiffFrame.button(
                "Rebase Current onto…",
                "Replay the current branch on the selected one",
                () -> withSelected(actions::rebaseOnto)
            ),
            DiffFrame.button("Delete…", "Delete the selected branch", () -> withSelected(actions::deleteBranch))
        );
    }

    @Override
    void reload() {
        actions.controller().read(this, repo -> repo.branches(), table::setRows);
    }

    private JPopupMenu menu() {
        var branch = table.selected();
        var menu = new JPopupMenu();
        var selected = table.selectedAll();
        if (selected.size() > 1) {
            var updatable = selected.stream().filter(BranchesView::updatable).toList();
            var label = (updatable.size() == 1) ? "Update " + updatable.getFirst().name() : "Update " + updatable.size() + " Branches";
            var update = LogView.item(label, () -> actions.update(updatable));
            update.setEnabled(!updatable.isEmpty());
            update.setToolTipText("Fetch the selected branches' upstream branches and bring them up to date, without checking them out");
            menu.add(update);
            return menu;
        }
        if (!branch.current()) {
            menu.add(LogView.item("Checkout", () -> actions.checkout(branch)));
        }
        menu.add(LogView.item("New Branch from " + branch.name() + "…", () -> actions.newBranch(branch.name())));
        if (!branch.isRemote() && !branch.current() && (branch.worktree() == null)) {
            menu.add(LogView.item("New Worktree for " + branch.name() + "…", () -> actions.newWorktree(branch.name(), null)));
        }
        if (!branch.current()) {
            menu.addSeparator();
            menu.add(LogView.item("Compare with Current", () -> actions.compareWithCurrent(branch)));
            menu.add(LogView.item("Merge into Current…", () -> actions.merge(branch)));
            menu.add(LogView.item("Rebase Current onto " + branch.name() + "…", () -> actions.rebaseOnto(branch)));
        }
        menu.addSeparator();
        if (!branch.isRemote()) {
            menu.add(updateItem(branch, () -> actions.update(List.of(branch))));
        }
        if (branch.current()) {
            menu.add(LogView.item("Push…", () -> actions.push(false)));
            menu.add(LogView.item("Pull", () -> actions.pull(false)));
        }
        if (!branch.isRemote()) {
            menu.add(LogView.item("Rename…", () -> actions.renameBranch(branch)));
        }
        if (!branch.current()) {
            var label = branch.isRemote() ? "Delete on " + branch.remote() + "…" : "Delete…";
            menu.add(LogView.item(label, () -> actions.deleteBranch(branch)));
        }
        return menu;
    }

    /**
     * Update for a local branch: it fetches the branch's upstream branch and brings the branch up to it, checked out or
     * not, as IntelliJ IDEA's does. Shown for every local branch, and disabled, saying why, for one it cannot update.
     */
    static JMenuItem updateItem(Branch branch, Runnable update) {
        var item = LogView.item("Update", update);
        var reason = notUpdatable(branch);
        item.setEnabled(reason == null);
        if (reason != null) {
            item.setToolTipText(reason);
        } else if (branch.current()) {
            item.setToolTipText("Pull " + branch.upstream() + " into " + branch.name());
        } else {
            item.setToolTipText("Fetch " + branch.upstream() + " and bring " + branch.name() + " up to it, without checking it out");
        }
        return item;
    }

    /**
     * Why Update cannot bring a local branch up to date, or null when it can.
     */
    static String notUpdatable(Branch branch) {
        if (branch.upstream() == null) {
            return branch.name() + " tracks no remote branch: push it with an upstream first";
        }
        if (branch.upstreamGone()) {
            return branch.name() + "'s remote branch " + branch.upstream() + " is gone";
        }
        if (!branch.current() && (branch.worktree() != null)) {
            return branch.name() + " is checked out in " + branch.worktree() + ": update it there";
        }
        return null;
    }

    /**
     * Whether Update can bring a branch up to date: a local one with an upstream branch, checked out here or nowhere.
     */
    static boolean updatable(Branch branch) {
        return !branch.isRemote() &&
            (branch.upstream() != null) &&
            !branch.upstreamGone() &&
            (branch.current() || (branch.worktree() == null));
    }

    private void withSelected(Consumer<Branch> action) {
        var branch = table.selected();
        if (branch != null) {
            action.accept(branch);
        }
    }

    /**
     * The folder of the worktree that has the branch checked out: its name, or "(this window)" for this one.
     */
    private String worktree(Branch branch) {
        if (branch.worktree() == null) {
            return "";
        }
        var folder = Path.of(branch.worktree());
        var repo = actions.controller().repository();
        if ((repo != null) && folder.equals(repo.workTree())) {
            return "(this window)";
        }
        return String.valueOf(folder.getFileName());
    }

    private static String upstream(Branch branch) {
        if (branch.upstream() == null) {
            return "";
        }
        var tracking = branch.tracking();
        return tracking.isEmpty() ? branch.upstream() : branch.upstream() + "  " + tracking;
    }
}
