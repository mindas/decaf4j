package decaf4j.views;

import decaf4j.models.FileSearch;
import decaf4j.models.TextSearch;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Edit › Find in Files and Edit › Replace in Files: what to look for, with Match case, Words and Regex as in Find,
 * which files (a file mask such as {@code *.java, *.kt}), and in which folder of the project; to replace, also what to
 * replace each match with. Find starts the search, whose results show in the search panel, with what each match becomes
 * when replacing; Replace All searches and then replaces every match found. The dialog says what is wrong while the
 * search cannot run.
 */
final class FindInFilesDialog extends JDialog {

    /**
     * What the dialog was filled in with: the folder is relative to the project's, and empty for all of it.
     */
    value record Options(String query, boolean matchCase, boolean words, boolean regex, String mask, String folder, String replace) {

        static final Options DEFAULT = new Options("", false, false, false, "", "", "");

        Options {
            replace = (replace == null) ? "" : replace;
        }

        Options(String query, boolean matchCase, boolean words, boolean regex, String mask, String folder) {
            this(query, matchCase, words, regex, mask, folder, "");
        }

        TextSearch search() {
            return new TextSearch(query, matchCase, words, regex);
        }

        Options withQuery(String changed) {
            return new Options(changed, matchCase, words, regex, mask, folder, replace);
        }

        Options withFolder(String changed) {
            return new Options(query, matchCase, words, regex, mask, changed, replace);
        }

        Options withReplace(String changed) {
            return new Options(query, matchCase, words, regex, mask, folder, changed);
        }

        /**
         * The folder to search in a project.
         */
        Path folderIn(Path root) {
            return folder.isBlank() ? root : root.resolve(folder.strip()).normalize();
        }

        /**
         * Why a search with these options cannot run, or null when it can; an empty text when there is nothing to find.
         */
        String problem(Path root, boolean replacing) {
            if (query.isEmpty()) {
                return "";
            }
            var searchProblem = search().problem();
            if (searchProblem != null) {
                return searchProblem;
            }
            var replaceProblem = replacing ? search().replacementProblem(replace) : null;
            if (replaceProblem != null) {
                return replaceProblem;
            }
            var maskProblem = new FileSearch.FileMask(mask).problem();
            if (maskProblem != null) {
                return maskProblem;
            }
            if (!Files.isDirectory(folderIn(root))) {
                return "There is no folder " + folder.strip() + " in the project";
            }
            return null;
        }

        /**
         * A short description, for the list of searches: what was looked for (and what it is replaced with, when
         * replacing), how, and where.
         */
        String label(boolean replacing) {
            var label = new StringBuilder(replacing ? "Replace “" : "“").append(query).append("”");
            if (replacing) {
                label.append(" with “").append(replace).append("”");
            }
            var how = new StringBuilder();
            if (matchCase) {
                how.append(", case");
            }
            if (words) {
                how.append(", words");
            }
            if (regex) {
                how.append(", regex");
            }
            if (!mask.isBlank()) {
                how.append(", ").append(mask.strip());
            }
            if (!how.isEmpty()) {
                label.append(" (").append(how.substring(2)).append(")");
            }
            label.append(folder.isBlank() ? " in the project" : " in " + folder.strip());
            return label.toString();
        }
    }

    /**
     * What the dialog starts: a search with {@code options}, which replaces when {@code replacing}, and replaces every
     * match it finds as soon as it ends when {@code replaceAll}.
     */
    value record Start(Options options, boolean replacing, boolean replaceAll) {
    }

    private final Path root;
    private final boolean replacing;
    private final Consumer<Start> onFind;
    private final JTextField findField = new JTextField(36);
    private final JTextField replaceField = new JTextField(36);
    private final JCheckBox matchCase = new JCheckBox("Match case");
    private final JCheckBox words = new JCheckBox("Words");
    private final JCheckBox regex = new JCheckBox("Regex");
    private final JTextField maskField = new JTextField(36);
    private final JTextField folderField = new JTextField(30);
    private final JLabel problem = new JLabel(" ");
    private final JButton findButton = new JButton("Find");
    private final JButton replaceAllButton = new JButton("Replace All");

    FindInFilesDialog(Window owner, Path root, Options options, boolean replacing, Consumer<Start> onFind) {
        super(owner, replacing ? "Replace in Files" : "Find in Files", ModalityType.MODELESS);
        this.root = root;
        this.replacing = replacing;
        this.onFind = onFind;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        findField.setText(options.query());
        replaceField.setText(options.replace());
        matchCase.setSelected(options.matchCase());
        words.setSelected(options.words());
        regex.setSelected(options.regex());
        maskField.setText(options.mask());
        folderField.setText(options.folder());
        maskField.putClientProperty("JTextField.placeholderText", "All files, or such as *.java, *.kt, !*Test.java");
        folderField.putClientProperty("JTextField.placeholderText", "The whole project");
        matchCase.setMnemonic(KeyEvent.VK_C);
        words.setMnemonic(KeyEvent.VK_W);
        regex.setMnemonic(KeyEvent.VK_X);

        var form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 4, 12));
        var at = new GridBagConstraints();
        at.insets = new Insets(3, 3, 3, 3);
        at.anchor = GridBagConstraints.WEST;
        var row = 0;
        addRow(form, at, row++, "Find:", findField);
        if (replacing) {
            replaceField.putClientProperty("JTextField.placeholderText", "Nothing: the matches are removed");
            replaceField.setToolTipText("With Regex, $1 or ${name} stands for what a group matched, and \\$ for a dollar sign");
            addRow(form, at, row++, "Replace with:", replaceField);
        }
        var switches = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        switches.add(matchCase);
        switches.add(words);
        switches.add(regex);
        addRow(form, at, row++, "", switches);
        addRow(form, at, row++, "File mask:", maskField);
        var folderRow = new JPanel(new BorderLayout(4, 0));
        folderRow.add(folderField, BorderLayout.CENTER);
        var choose = new JButton("Choose…");
        choose.addActionListener(_ -> chooseFolder());
        folderRow.add(choose, BorderLayout.EAST);
        addRow(form, at, row++, "Folder:", folderRow);
        at.gridx = 1;
        at.gridy = row;
        at.fill = GridBagConstraints.HORIZONTAL;
        Theme.follow(problem, () -> problem.setForeground(Theme.problem()));
        form.add(problem, at);

        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        findButton.addActionListener(_ -> find());
        buttons.add(findButton);
        if (replacing) {
            findButton.setToolTipText("Lists the matches with what each becomes, to replace from the search panel");
            replaceAllButton.setToolTipText("Finds the matches and replaces them all, after asking");
            replaceAllButton.addActionListener(_ -> replaceAll());
            buttons.add(replaceAllButton);
        }
        buttons.add(cancel);
        var content = new JPanel(new BorderLayout());
        content.add(form, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(findButton);
        getRootPane().registerKeyboardAction(_ -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);

        var changed = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                check();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                check();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                check();
            }
        };
        for (var field : List.of(findField, replaceField, maskField, folderField)) {
            field.getDocument().addDocumentListener(changed);
        }
        for (var box : List.of(matchCase, words, regex)) {
            box.addActionListener(_ -> check());
        }
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent event) {
                findField.selectAll();
                findField.requestFocusInWindow();
            }
        });
        check();
        pack();
        setLocationRelativeTo(owner);
    }

    private static void addRow(JPanel form, GridBagConstraints at, int row, String label, JComponent field) {
        at.gridy = row;
        at.gridx = 0;
        at.weightx = 0;
        at.fill = GridBagConstraints.NONE;
        form.add(new JLabel(label), at);
        at.gridx = 1;
        at.weightx = 1;
        at.fill = GridBagConstraints.HORIZONTAL;
        form.add(field, at);
    }

    private void chooseFolder() {
        var chooser = new JFileChooser(options().folderIn(root).toFile());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        var chosen = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        folderField.setText(chosen.startsWith(root) ? root.relativize(chosen).toString() : chosen.toString());
    }

    /**
     * What the dialog holds now.
     */
    Options options() {
        return new Options(
            findField.getText(),
            matchCase.isSelected(),
            words.isSelected(),
            regex.isSelected(),
            maskField.getText().strip(),
            folderField.getText().strip(),
            replaceField.getText()
        );
    }

    private void check() {
        var reason = options().problem(root, replacing);
        findButton.setEnabled(reason == null);
        replaceAllButton.setEnabled(reason == null);
        problem.setText(((reason == null) || reason.isEmpty()) ? " " : reason);
    }

    /**
     * Starts the search, when it can run, and closes the dialog.
     */
    void find() {
        start(false);
    }

    /**
     * Starts the search, when it can run, to replace every match it finds, and closes the dialog.
     */
    void replaceAll() {
        start(true);
    }

    private void start(boolean replaceAll) {
        var options = options();
        if (options.problem(root, replacing) != null) {
            return;
        }
        dispose();
        var started = new Start(options, replacing, replacing && replaceAll);
        SwingUtilities.invokeLater(() -> onFind.accept(started));
    }

    boolean isReplacing() {
        return replacing;
    }

    JTextField replaceField() {
        return replaceField;
    }

    JButton replaceAllButton() {
        return replaceAllButton;
    }

    JTextField findField() {
        return findField;
    }

    JTextField maskField() {
        return maskField;
    }

    JTextField folderField() {
        return folderField;
    }

    JCheckBox matchCaseBox() {
        return matchCase;
    }

    JCheckBox wordsBox() {
        return words;
    }

    JCheckBox regexBox() {
        return regex;
    }

    JButton findButton() {
        return findButton;
    }

    String problem() {
        return problem.getText();
    }
}
