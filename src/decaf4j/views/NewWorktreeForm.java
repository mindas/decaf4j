package decaf4j.views;

import com.google.common.html.HtmlEscapers;
import java.awt.Color;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * What New Worktree asks: a name, which is also the branch's, and what to run there; and, behind Options, the branch
 * it starts from, the command that resumes its agent, and its folder, beside the repository in
 * {@code <repository>-worktrees/<name>}. A name that is an existing branch, not checked out anywhere, checks that branch
 * out instead. What it is going to do is said under the fields as they change, and so is what is wrong with them,
 * which keeps the dialog's Create button disabled.
 */
final class NewWorktreeForm {

    /**
     * The worktree to make: its name and branch, its folder, the branch to start a new branch from, whether the branch
     * exists already, and the agent command to run there ("" for a shell) and the one that resumes it.
     */
    value record Request(String name, Path folder, String from, boolean existing, String command, String resume) {
    }

    static final List<String> COMMANDS = List.of("claude", "codex", "gemini", "opencode");

    private final Path worktrees;
    private final List<String> branches;
    private final Map<String, Path> checkedOut;
    private final JTextField name = new JTextField(24);
    private final JComboBox<String> run;
    private final JComboBox<String> from;
    private final JTextField resume = new JTextField(24);
    private final JTextField folder = new JTextField(36);
    private final JLabel summary = new JLabel();
    private final JLabel problemLabel = new JLabel();
    private final JButton options = new JButton("Options…");
    private final List<JComponent> optional = new ArrayList<>();
    private final JPanel panel = new JPanel(new GridBagLayout());
    private final List<Consumer<Boolean>> validity = new ArrayList<>();
    private boolean folderEdited;
    private boolean settingFolder;

    /**
     * A form for a worktree of the repository whose main worktree is {@code repository}, starting from {@code current}
     * unless told otherwise, among the local {@code branches}, some {@code checkedOut} in worktrees already; the name
     * is {@code name} when given, else one not used yet; {@code command} is what ran last ("" for nothing).
     */
    NewWorktreeForm(Path repository,
                    String current,
                    List<String> branches,
                    Map<String, Path> checkedOut,
                    String command,
                    String name,
                    String start) {
        this.worktrees = repository.toAbsolutePath().normalize().resolveSibling(repository.getFileName() + "-worktrees");
        this.branches = List.copyOf(branches);
        this.checkedOut = Map.copyOf(checkedOut);
        var commands = new ArrayList<String>();
        commands.add("");
        commands.addAll(COMMANDS);
        if (!command.isBlank() && !commands.contains(command)) {
            commands.add(1, command);
        }
        run = new JComboBox<>(commands.toArray(String[]::new));
        run.setEditable(true);
        run.setSelectedItem(command.isBlank() ? COMMANDS.getFirst() : command);
        run.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                var text = "".equals(value) ? "Nothing: a shell" : value;
                return super.getListCellRendererComponent(list, text, index, selected, focused);
            }
        });
        run.setToolTipText("The agent to run in the worktree, as typed at a shell's prompt; empty for a shell");
        var starts = new ArrayList<>(branches);
        if (!starts.contains(current)) {
            starts.addFirst(current);
        }
        from = new JComboBox<>(starts.toArray(String[]::new));
        from.setEditable(true);
        from.setSelectedItem((start == null) ? current : start);
        from.setToolTipText("The branch, tag or commit the new branch starts from, and is compared with and merged into");
        resume.setText(WorktreesPanel.resumeFor(runCommand()));
        resume.setToolTipText("What runs the agent again where it left off, when decaf4j starts again or it is started again");
        this.name.setText((name == null) ? freeName() : name);
        this.name.selectAll();
        summary.setForeground(Theme.hint());
        problemLabel.setForeground(errorColour());
        options.putClientProperty("JButton.buttonType", "borderless");
        options.addActionListener(_ -> showOptions(!folder.isShowing()));
        layOut();
        suggestFolder();
        this.name.getDocument().addDocumentListener(FindBar.changes(() -> {
            suggestFolder();
            changed();
        }));
        folder.getDocument().addDocumentListener(FindBar.changes(() -> {
            if (!settingFolder) {
                folderEdited = true;
            }
            changed();
        }));
        run.addActionListener(_ -> {
            resume.setText(WorktreesPanel.resumeFor(runCommand()));
            changed();
        });
        from.addActionListener(_ -> changed());
        showOptions(false);
        changed();
    }

    private static Color errorColour() {
        var colour = UIManager.getColor("Component.error.focusedBorderColor");
        return (colour == null) ? Color.RED : colour;
    }

    private void layOut() {
        var at = new GridBagConstraints();
        at.insets = new Insets(3, 3, 3, 3);
        at.anchor = GridBagConstraints.WEST;
        row(at, 0, "Name:", name, false);
        row(at, 1, "Run:", run, false);
        row(at, 2, "From:", from, true);
        row(at, 3, "Resume with:", resume, true);
        row(at, 4, "Folder:", folder, true);
        at.gridx = 0;
        at.gridy = 5;
        at.gridwidth = 2;
        at.fill = GridBagConstraints.HORIZONTAL;
        panel.add(summary, at);
        at.gridy = 6;
        panel.add(problemLabel, at);
        at.gridy = 7;
        at.fill = GridBagConstraints.NONE;
        panel.add(options, at);
    }

    private void row(GridBagConstraints at, int y, String label, JComponent field, boolean isOptional) {
        var words = new JLabel(label);
        at.gridy = y;
        at.gridx = 0;
        at.weightx = 0;
        at.gridwidth = 1;
        at.fill = GridBagConstraints.NONE;
        panel.add(words, at);
        at.gridx = 1;
        at.weightx = 1;
        at.fill = GridBagConstraints.HORIZONTAL;
        panel.add(field, at);
        if (isOptional) {
            optional.add(words);
            optional.add(field);
        }
    }

    /**
     * Shows or hides the fields behind Options, and fits the dialog to them.
     */
    void showOptions(boolean show) {
        for (var each : optional) {
            each.setVisible(show);
        }
        options.setText(show ? "Fewer Options" : "Options…");
        panel.revalidate();
        var window = SwingUtilities.getWindowAncestor(panel);
        if (window != null) {
            window.pack();
        }
    }

    /**
     * The first name of the form {@code task-N} that is neither a branch nor a folder yet.
     */
    private String freeName() {
        for (var n = 1; ; n++) {
            var candidate = "task-" + n;
            if (!branches.contains(candidate) && !Files.exists(worktrees.resolve(candidate))) {
                return candidate;
            }
        }
    }

    private void suggestFolder() {
        if (folderEdited) {
            return;
        }
        var leaf = name.getText().strip().replaceAll("[^A-Za-z0-9._-]+", "-");
        settingFolder = true;
        folder.setText(worktrees.resolve(leaf.isEmpty() ? "worktree" : leaf).toString());
        settingFolder = false;
    }

    private String runCommand() {
        var chosen = run.isEditable() ? run.getEditor().getItem() : run.getSelectedItem();
        return (chosen == null) ? "" : chosen.toString().strip();
    }

    private String fromText() {
        var chosen = from.getSelectedItem();
        return (chosen == null) ? "" : chosen.toString().strip();
    }

    private void changed() {
        var problem = problem();
        problemLabel.setText((problem == null) ? " " : problem);
        summary.setText(describe());
        for (var each : validity) {
            each.accept(problem == null);
        }
    }

    /**
     * Tells {@code listener} whether the form can be accepted, now and whenever that may change.
     */
    void onValidity(Consumer<Boolean> listener) {
        validity.add(listener);
        listener.accept(problem() == null);
    }

    /**
     * What is wrong with the form, in words, or null when it is fine.
     */
    String problem() {
        var text = name.getText().strip();
        if (text.isEmpty()) {
            return "Name the worktree.";
        }
        if (!isBranchName(text)) {
            return "\"" + text + "\" cannot be a git branch's name.";
        }
        var elsewhere = checkedOut.get(text);
        if (elsewhere != null) {
            return text + " is checked out in " + elsewhere + " already.";
        }
        if (!branches.contains(text) && fromText().isEmpty()) {
            return "Say what the new branch starts from.";
        }
        var where = folderPath();
        if (where == null) {
            return "The folder is not a path.";
        }
        if (isUsed(where)) {
            return where + " is not empty.";
        }
        return null;
    }

    private Path folderPath() {
        try {
            var text = folder.getText().strip();
            return text.isEmpty() ? null : Path.of(text).toAbsolutePath().normalize();
        } catch (InvalidPathException _) {
            return null;
        }
    }

    private static boolean isUsed(Path where) {
        if (!Files.exists(where)) {
            return false;
        }
        if (!Files.isDirectory(where)) {
            return true;
        }
        try (var entries = Files.list(where)) {
            return entries.findAny().isPresent();
        } catch (IOException _) {
            return true;
        }
    }

    /**
     * Whether git takes {@code text} as a branch's name, by the rules {@code git check-ref-format --branch} follows.
     */
    static boolean isBranchName(String text) {
        if (text.isEmpty() || text.equals("@") || text.startsWith("-") || text.startsWith("/") || text.endsWith("/")) {
            return false;
        }
        if (text.endsWith(".") || text.endsWith(".lock") || text.contains("..") || text.contains("@{") || text.contains("//")) {
            return false;
        }
        for (var part : text.split("/")) {
            if (part.startsWith(".") || part.endsWith(".lock")) {
                return false;
            }
        }
        return text.chars().noneMatch(c -> (c <= ' ') || (c == 127) || ("~^:?*[\\".indexOf(c) >= 0));
    }

    /**
     * What Create is going to do, in a sentence.
     */
    String describe() {
        var text = name.getText().strip();
        var where = folderPath();
        if (text.isEmpty() || (where == null)) {
            return " ";
        }
        var html = HtmlEscapers.htmlEscaper();
        var branch = branches.contains(text)
            ? "Checks out the existing branch <b>" + html.escape(text) + "</b>"
            : "A new branch <b>" + html.escape(text) + "</b> from " + html.escape(fromText());
        var command = runCommand();
        var then = command.isEmpty() ? ", with a shell there." : ", running " + html.escape(command) + " there.";
        return "<html><body style='width: 380px'>" + branch + ", in " + html.escape(where.toString()) + then + "</body></html>";
    }

    /**
     * What the form asks for; only when {@link #problem()} is null.
     */
    Request request() {
        var text = name.getText().strip();
        var existing = branches.contains(text);
        return new Request(text, folderPath(), existing ? "" : fromText(), existing, runCommand(), resume.getText().strip());
    }

    JComponent component() {
        return panel;
    }

    JTextField nameField() {
        return name;
    }

    JComboBox<String> runBox() {
        return run;
    }

    JComboBox<String> fromBox() {
        return from;
    }

    JTextField resumeField() {
        return resume;
    }

    JTextField folderField() {
        return folder;
    }

    JButton optionsButton() {
        return options;
    }
}
