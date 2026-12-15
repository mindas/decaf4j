package decaf4j.views;

import decaf4j.git.Stash;
import java.util.List;
import java.util.function.Consumer;

/**
 * Stashed changes; double-click shows a stash's changes.
 */
final class StashesView extends GitTab {

    private final GitActions actions;
    private final RowTable<Stash> table = new RowTable<>(List.of(
        new RowTable.Column<>("Stash", Stash::ref, 100),
        new RowTable.Column<>("Message", Stash::message, 0)
    ));

    StashesView(GitActions actions) {
        this.actions = actions;
        table.onActivate(actions::showStash);
        layOut(
            table,
            DiffFrame.button("Stash Changes…", "Put the uncommitted changes aside", actions::stash),
            DiffFrame.button("Show", "The selected stash's changes", () -> withSelected(actions::showStash)),
            DiffFrame.button("Apply", "Apply the selected stash and keep it", () -> withSelected(stash -> actions.unstash(stash, false))),
            DiffFrame.button("Pop", "Apply the selected stash and drop it", () -> withSelected(stash -> actions.unstash(stash, true))),
            DiffFrame.button("Drop…", "Delete the selected stash", () -> withSelected(actions::dropStash))
        );
    }

    @Override
    void reload() {
        actions.controller().read(this, repo -> repo.stashes(), table::setRows);
    }

    private void withSelected(Consumer<Stash> action) {
        var stash = table.selected();
        if (stash != null) {
            action.accept(stash);
        }
    }
}
