package decaf4j.views;

import decaf4j.git.FileStatus;
import decaf4j.git.Operation;
import decaf4j.git.Status;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.WindowConstants;

/**
 * The files a merge, rebase, pull, cherry-pick, revert or stash left in conflict. Each can be merged in the
 * three-way merge window (its result is saved over the file and marked resolved), or settled by taking one side
 * whole. Once none are left, the operation can be continued; it can also be aborted at any time.
 */
final class ConflictsWindow extends JFrame {

    private final GitActions actions;
    private final JLabel header = new JLabel();
    private final RowTable<FileStatus> table = new RowTable<>(List.of(
        new RowTable.Column<>("File", FileStatus::path, 0),
        new RowTable.Column<>("What happened", FileStatus::conflictDescription, 180)
    ));
    private final JButton acceptLeft;
    private final JButton acceptRight;
    private final JButton continueButton;
    private final JButton skipButton;
    private final JButton abortButton;

    ConflictsWindow(GitActions actions) {
        super("Conflicts — decaf4j", Windows.configuration());
        this.actions = actions;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setIconImages(Logo.icons());
        table.onActivate(this::merge);
        acceptLeft = DiffFrame.button(
            "Accept Ours",
            "Resolve the selected files by taking our side whole",
            () -> withSelected(chosen -> actions.acceptSide(chosen, true))
        );
        acceptRight = DiffFrame.button(
            "Accept Theirs",
            "Resolve the selected files by taking their side whole",
            () -> withSelected(chosen -> actions.acceptSide(chosen, false))
        );
        var files = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        files.add(
            DiffFrame.button(
                "Merge…",
                "Merge the selected file in the three-way merge window",
                () -> withSelected(chosen -> merge(chosen.getFirst()))
            )
        );
        files.add(acceptLeft);
        files.add(acceptRight);
        files.add(
            DiffFrame.button(
                "Mark Resolved",
                "Take the selected files as they are in the working tree",
                () -> withSelected(actions::markResolved)
            )
        );
        continueButton = DiffFrame.button("Continue", "Continue the operation", actions::continueOperation);
        skipButton = DiffFrame.button("Skip Commit", "Drop the commit that stopped the operation", actions::skipStep);
        abortButton = DiffFrame.button("Abort", "Go back to before the operation started", actions::abortOperation);
        var operation = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        operation.add(continueButton);
        operation.add(skipButton);
        operation.add(abortButton);
        operation.add(DiffFrame.button("Close", "Close this window; the conflicts stay", this::dispose));
        header.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        var top = new JPanel(new BorderLayout());
        top.add(header, BorderLayout.CENTER);
        top.add(files, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(operation, BorderLayout.SOUTH);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        setSize(820, 480);
        Windows.centreOnOpener(this);
    }

    void update(Status status) {
        var conflicts = (status == null) ? List.<FileStatus>of() : status.conflicts();
        var operation = (status == null) ? Operation.NONE : status.operation();
        table.setRows(conflicts);
        if ((table.getSelectedRow() < 0) && !conflicts.isEmpty()) {
            table.setRowSelectionInterval(0, 0);
        }
        var what = (operation == Operation.NONE) ? "Conflicts" : operation.label();
        var left = conflicts.isEmpty() ? "all conflicts are resolved" : GitActions.count(conflicts.size(), "file") + " to resolve";
        var next = (operation == Operation.NONE) ? "" : (conflicts.isEmpty() ? " Continue to finish the " + operation.command() + "." : "");
        header.setText("<html><b>" + what + "</b>: " + left + "." + next + "</html>");
        continueButton.setEnabled((operation != Operation.NONE) && conflicts.isEmpty());
        skipButton.setVisible(operation.canSkip());
        abortButton.setEnabled(operation != Operation.NONE);
        if (!conflicts.isEmpty()) {
            actions.controller().read(this, repo -> repo.conflictLabels(), labels -> {
                acceptLeft.setText("Accept " + labels.ours());
                acceptRight.setText("Accept " + labels.theirs());
            });
        }
    }

    private void merge(FileStatus file) {
        var bothSides = file.conflictDescription().equals("both modified") || file.conflictDescription().equals("both added");
        if (!bothSides) {
            actions.error("Merge", file.path() + " was " + file.conflictDescription() + ", so there is nothing to merge line by line.\n"
                + "Accept one side: the side without the file deletes it.");
            return;
        }
        actions.mergeConflict(file);
    }

    private void withSelected(Consumer<List<FileStatus>> action) {
        var files = table.selectedAll();
        if (files.isEmpty()) {
            actions.error("Conflicts", "Select a file first.");
            return;
        }
        action.accept(files);
    }
}
