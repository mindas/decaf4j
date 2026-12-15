package decaf4j.views;

import decaf4j.git.FileStatus;
import decaf4j.git.Operation;
import decaf4j.git.Status;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.DropMode;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.TransferHandler;

/**
 * The working tree's changes and the commit form: conflicts (while there are any), staged changes, unstaged
 * changes and new files, with buttons to move files between them, and a message box to commit what is staged.
 * Files can also be dragged from one list to the other with the mouse. Double-clicking a file shows its diff. Each
 * file is drawn in the colour of its status.
 */
final class ChangesView extends JPanel {

    /**
     * The files being dragged out of the staged or the unstaged list, while the drag lasts.
     */
    private value record Dragged(boolean fromStaged, List<FileStatus> files) {}

    private final GitActions actions;
    private final DefaultListModel<FileStatus> conflictsModel = new DefaultListModel<>();
    private final DefaultListModel<FileStatus> stagedModel = new DefaultListModel<>();
    private final DefaultListModel<FileStatus> unstagedModel = new DefaultListModel<>();
    private final JList<FileStatus> conflicts = list(conflictsModel, false);
    private final JList<FileStatus> staged = list(stagedModel, true);
    private final JList<FileStatus> unstaged = list(unstagedModel, false);
    private final JLabel conflictsTitle = new JLabel();
    private final JLabel stagedTitle = new JLabel();
    private final JLabel unstagedTitle = new JLabel();
    private final JPanel conflictsSection;
    private final JLabel operation = new JLabel();
    private final JPanel operationBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    private final JTextArea message = new JTextArea(5, 40);
    private final JCheckBox amend = new JCheckBox("Amend last commit");
    private String prefilled = "";
    private Dragged dragged;

    ChangesView(GitActions actions) {
        super(new BorderLayout());
        this.actions = actions;
        conflictsSection = section(conflictsTitle, conflicts, DiffFrame.button("Resolve…", "Open the conflicts", actions::showConflicts));
        conflicts.addMouseListener(onDoubleClick(file -> actions.mergeConflict(file)));
        staged.addMouseListener(onDoubleClick(file -> actions.showChange(all(stagedModel), file, true)));
        unstaged.addMouseListener(onDoubleClick(file -> actions.showChange(all(unstagedModel), file, false)));
        onShowDiff(staged, () -> showSelected(staged, stagedModel, true));
        onShowDiff(unstaged, () -> showSelected(unstaged, unstagedModel, false));
        dragBetween(staged, true);
        dragBetween(unstaged, false);
        var stagedSection = section(
            stagedTitle,
            staged,
            DiffFrame.button(
                "Unstage",
                "Take the selected files out of the next commit",
                () -> actions.unstage(staged.getSelectedValuesList())
            ),
            DiffFrame.button("Unstage All", "Take everything out of the next commit", () -> actions.unstage(all(stagedModel))),
            DiffFrame.button("Diff", "Compare HEAD with the staged file", () -> showSelected(staged, stagedModel, true))
        );
        var unstagedSection = section(
            unstagedTitle,
            unstaged,
            DiffFrame.button("Stage", "Add the selected files to the next commit", () -> actions.stage(unstaged.getSelectedValuesList())),
            DiffFrame.button("Stage All", "Add every change to the next commit", () -> actions.stage(all(unstagedModel))),
            DiffFrame.button("Discard…", "Throw away the selected files' changes", () -> discardSelected()),
            DiffFrame.button("Diff", "Compare the staged file with the working copy", () -> showSelected(unstaged, unstagedModel, false))
        );
        var files = new JPanel();
        files.setLayout(new BoxLayout(files, BoxLayout.Y_AXIS));
        files.add(conflictsSection);
        var lists = new JPanel(new GridLayout(2, 1, 0, 6));
        lists.add(stagedSection);
        lists.add(unstagedSection);
        files.add(lists);

        var commitPanel = new JPanel(new BorderLayout(0, 6));
        commitPanel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        commitPanel.add(new JLabel("Commit message"), BorderLayout.NORTH);
        message.setLineWrap(true);
        message.setWrapStyleWord(true);
        Theme.followEditorFont(message);
        commitPanel.add(new JScrollPane(message), BorderLayout.CENTER);
        var commitButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        commitButtons.add(amend);
        commitButtons.add(DiffFrame.button("Commit", "Commit the staged changes (Ctrl+Enter)", () -> commit(false)));
        commitButtons.add(DiffFrame.button("Commit and Push…", "Commit, then show what pushing the branch sends", () -> commit(true)));
        commitPanel.add(commitButtons, BorderLayout.SOUTH);
        amend.addActionListener(_ -> amendToggled());
        DiffFrame.bindKey(message, "ctrl ENTER", () -> commit(false));

        operationBar.add(operation);
        operationBar.add(DiffFrame.button("Resolve…", "Open the conflicts", actions::showConflicts));
        operationBar.add(DiffFrame.button("Continue", "Continue once the conflicts are resolved", actions::continueOperation));
        operationBar.add(DiffFrame.button("Abort", "Go back to before it started", actions::abortOperation));
        operationBar.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        operationBar.setVisible(false);

        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, files, commitPanel);
        split.setResizeWeight(0.55);
        split.setBorder(BorderFactory.createEmptyBorder());
        add(operationBar, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
    }

    /**
     * The staged list, for tests.
     */
    JList<FileStatus> stagedList() {
        return staged;
    }

    /**
     * The unstaged list, for tests.
     */
    JList<FileStatus> unstagedList() {
        return unstaged;
    }

    /**
     * Puts the cursor in the commit message.
     */
    void focusMessage() {
        message.requestFocusInWindow();
    }

    void update(Status status) {
        replace(conflictsModel, (status == null) ? List.of() : status.conflicts());
        replace(stagedModel, (status == null) ? List.of() : status.staged());
        replace(unstagedModel, (status == null) ? List.of() : status.unstaged());
        conflictsTitle.setText("Conflicts (" + conflictsModel.size() + ")");
        stagedTitle.setText("Staged (" + stagedModel.size() + ")");
        unstagedTitle.setText("Changes (" + unstagedModel.size() + ")");
        conflictsSection.setVisible(!conflictsModel.isEmpty());
        var inProgress = (status != null) && (status.operation() != Operation.NONE);
        operationBar.setVisible(inProgress);
        if (inProgress) {
            var count = status.conflicts().size();
            var left = (count == 0) ? "conflicts resolved, ready to continue" : GitActions.count(count, "conflict") + " to resolve";
            operation.setText("<html><b>" + status.operation().label() + "</b> — " + left + "</html>");
        }
        var repo = actions.controller().repository();
        var prepared = (repo == null) ? null : repo.preparedMessage();
        if ((prepared != null) && (message.getText().isBlank() || message.getText().equals(prefilled))) {
            message.setText(prepared);
            prefilled = prepared;
        }
        revalidate();
        repaint();
    }

    private void commit(boolean push) {
        actions.commit(message.getText(), amend.isSelected(), push, () -> {
            message.setText("");
            prefilled = "";
            amend.setSelected(false);
        });
    }

    private void amendToggled() {
        if (amend.isSelected() && message.getText().isBlank()) {
            actions.controller().read(repo -> repo.message("HEAD"), last -> {
                if (message.getText().isBlank()) {
                    message.setText(last);
                    prefilled = last;
                }
            });
        }
    }

    private void discardSelected() {
        var chosen = unstaged.getSelectedValuesList();
        if (chosen.isEmpty()) {
            actions.error("Discard", "Select the files whose changes to discard.");
            return;
        }
        actions.discard(chosen);
    }

    /**
     * Has Ctrl+D, IntelliJ's Show Diff, in a list of changes show the selected file's diff, as the Diff button does.
     */
    private static void onShowDiff(JList<FileStatus> list, Runnable show) {
        list.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(RevisionChangesView.SHOW_DIFF), "decaf4j.showDiff");
        list.getActionMap().put("decaf4j.showDiff", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                show.run();
            }
        });
    }

    private void dragBetween(JList<FileStatus> list, boolean forStaged) {
        list.setDragEnabled(true);
        list.setDropMode(DropMode.ON);
        list.setTransferHandler(new FileMover(list, forStaged));
    }

    /**
     * Lets the files selected in the staged or the unstaged list be dragged to the other one, which stages or unstages
     * them as the buttons do. Dropped anywhere else, or copied, they are their paths as text. An identity class because
     * Swing's TransferHandler is one.
     */
    final class FileMover extends TransferHandler {

        private final JList<FileStatus> list;
        private final boolean forStaged;

        private FileMover(JList<FileStatus> list, boolean forStaged) {
            this.list = list;
            this.forStaged = forStaged;
        }

        @Override
        public int getSourceActions(JComponent source) {
            return COPY_OR_MOVE;
        }

        @Override
        protected Transferable createTransferable(JComponent source) {
            var files = list.getSelectedValuesList();
            if (files.isEmpty()) {
                return null;
            }
            dragged = new Dragged(forStaged, files);
            return new StringSelection(String.join("\n", files.stream().map(FileStatus::path).toList()));
        }

        @Override
        protected void exportDone(JComponent source, Transferable data, int action) {
            dragged = null;
        }

        /**
         * Takes only files dragged from the other list: what is copied or comes from elsewhere is not a drag between
         * the two, which is the only time the field is set.
         */
        @Override
        public boolean canImport(TransferSupport support) {
            return (dragged != null) && (dragged.fromStaged() != forStaged);
        }

        @Override
        public boolean importData(TransferSupport support) {
            if (!canImport(support)) {
                return false;
            }
            if (forStaged) {
                actions.stage(dragged.files());
            } else {
                actions.unstage(dragged.files());
            }
            return true;
        }
    }

    private void showSelected(JList<FileStatus> list, DefaultListModel<FileStatus> model, boolean isStaged) {
        var file = list.getSelectedValue();
        if (file != null) {
            actions.showChange(all(model), file, isStaged);
        }
    }

    private static JPanel section(JLabel title, JList<FileStatus> list, JButton... buttons) {
        var panel = new JPanel(new BorderLayout(0, 2));
        panel.setBorder(BorderFactory.createEmptyBorder(4, 6, 2, 6));
        var header = new JPanel(new BorderLayout());
        header.add(title, BorderLayout.WEST);
        var bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        for (var button : buttons) {
            bar.add(button);
        }
        header.add(bar, BorderLayout.EAST);
        panel.add(header, BorderLayout.NORTH);
        panel.add(new JScrollPane(list), BorderLayout.CENTER);
        return panel;
    }

    private static JList<FileStatus> list(DefaultListModel<FileStatus> model, boolean forStaged) {
        var list = new JList<>(model);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
                var file = (FileStatus) value;
                var text = file.letter(forStaged) + "   " + file.path();
                if (file.originalPath() != null) {
                    text += "   ← " + file.originalPath();
                }
                if (file.isConflicted()) {
                    text += "   (" + file.conflictDescription() + ")";
                }
                var shown = super.getListCellRendererComponent(owner, text, index, selected, focused);
                if (!selected) {
                    shown.setForeground(Theme.color(FileStatuses.key(file)));
                }
                return shown;
            }
        });
        list.setVisibleRowCount(4);
        return list;
    }

    private static MouseAdapter onDoubleClick(Consumer<FileStatus> action) {
        return new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if ((event.getClickCount() == 2) &&
                    (event.getSource() instanceof JList<?> list) &&
                    (list.getSelectedValue() instanceof FileStatus file)) {
                    action.accept(file);
                }
            }
        };
    }

    private static void replace(DefaultListModel<FileStatus> model, List<FileStatus> files) {
        if (!files.equals(all(model))) {
            model.clear();
            model.addAll(files);
        }
    }

    private static List<FileStatus> all(DefaultListModel<FileStatus> model) {
        return Collections.list(model.elements());
    }
}
