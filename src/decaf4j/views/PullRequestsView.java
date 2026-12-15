package decaf4j.views;

import decaf4j.git.PullRequest;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JComboBox;
import javax.swing.JPopupMenu;

/**
 * The repository's pull requests on GitHub, read through gh when the tab is first shown or refreshed. Double-click
 * shows a pull request's changes, file by file.
 */
final class PullRequestsView extends GitTab {

    private final GitActions actions;
    private final JComboBox<String> state = new JComboBox<>(new String[] {"open", "closed", "merged", "all"});
    private final RowTable<PullRequest> table = new RowTable<>(List.of(
        new RowTable.Column<>("#", PullRequest::number, 60),
        new RowTable.Column<>("Title", pull -> (pull.draft() ? "[draft] " : "") + pull.title(), 0),
        new RowTable.Column<>("Author", PullRequest::author, 140),
        new RowTable.Column<>("Branch", pull -> pull.head() + " → " + pull.base(), 260),
        new RowTable.Column<>("State", PullRequest::state, 80)
    ));

    PullRequestsView(GitActions actions) {
        this.actions = actions;
        state.setMaximumSize(state.getPreferredSize());
        state.addActionListener(_ -> reload());
        table.onActivate(actions::showPullRequest);
        table.onMenu(this::menu);
        layOut(
            table,
            state,
            DiffFrame.button("Refresh", "Read the pull requests from GitHub again", this::reload),
            DiffFrame.button("Show Changes", "The files the selected pull request changes", () -> withSelected(actions::showPullRequest)),
            DiffFrame.button("Checkout", "Check out the selected pull request's branch", () -> withSelected(actions::checkoutPullRequest)),
            DiffFrame.button(
                "Merge…",
                "Merge the selected pull request on GitHub",
                () -> withSelected(pull -> actions.mergePullRequest(pull, this::reload))
            ),
            DiffFrame.button("Create…", "Open a pull request from the current branch", () -> actions.createPullRequest(this::reload))
        );
    }

    @Override
    boolean followsRepository() {
        return false;
    }

    @Override
    void reload() {
        actions.loadPullRequests((String) state.getSelectedItem(), table::setRows);
    }

    private JPopupMenu menu() {
        var pull = table.selected();
        var menu = new JPopupMenu();
        menu.add(LogView.item("Show Changes", () -> actions.showPullRequest(pull)));
        menu.add(LogView.item("Checkout", () -> actions.checkoutPullRequest(pull)));
        menu.add(LogView.item("Merge…", () -> actions.mergePullRequest(pull, this::reload)));
        menu.addSeparator();
        menu.add(LogView.item("Open in Browser", () -> actions.browse(pull.url())));
        return menu;
    }

    private void withSelected(Consumer<PullRequest> action) {
        var pull = table.selected();
        if (pull != null) {
            action.accept(pull);
        }
    }
}
