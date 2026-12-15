package decaf4j.views;

import decaf4j.models.Document;
import decaf4j.models.LineOffsets;
import decaf4j.models.Pos;
import decaf4j.models.TextSearch;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Find and Replace in one file: a bar above its editor with the text to find, Match case, Words and Regex, how many
 * matches there are and which one is selected, and, for Replace, the text to put in their place. Every match gets a
 * background in the editor, and the one chosen is selected. Matches are found as the text is typed, from where the
 * caret was; Enter (or F3) goes to the next, Shift+Enter (or Shift+F3) to the one before, going round at the end; Escape
 * closes the bar. Replace replaces the selected match and goes to the next; Replace All replaces them all as one change
 * that undo takes back.
 */
final class FindBar extends JPanel {

    /**
     * The most matches found, and shown, in one file.
     */
    static final int LIMIT = 10_000;

    /**
     * What was looked for last, in any file: a bar opened without a selection starts from it.
     */
    private static String lastQuery = "";

    private final CodeEditor editor;
    private final Document document;
    private final JTextField findField = new JTextField();
    private final JTextField replaceField = new JTextField();
    private final JCheckBox matchCase = new JCheckBox("Match case");
    private final JCheckBox words = new JCheckBox("Words");
    private final JCheckBox regex = new JCheckBox("Regex");
    private final JLabel status = new JLabel(" ");
    private final JButton replaceButton = new JButton("Replace");
    private final JButton replaceAllButton = new JButton("Replace All");
    private final JPanel replaceRow = new JPanel(new GridBagLayout());
    private List<TextSearch.Match> matches = List.of();
    private LineOffsets offsets;
    private int offsetsVersion = -1;
    private int searchedVersion = -1;
    private Pos anchor = new Pos(0, 0);
    private boolean statusIsProblem;
    private boolean refreshQueued;

    FindBar(CodeEditor editor, Document document) {
        super(new BorderLayout(0, 4));
        this.editor = editor;
        this.document = document;
        setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, UIManager.getColor("Component.borderColor")),
            BorderFactory.createEmptyBorder(4, 6, 4, 6)
        ));
        layOut();
        setVisible(false);
        findField.getDocument().addDocumentListener(changes(() -> {
            lastQuery = findField.getText();
            search(true);
        }));
        for (var option : List.of(matchCase, words, regex)) {
            option.setFocusable(false);
            option.addActionListener(_ -> search(true));
        }
        matchCase.setMnemonic(KeyEvent.VK_C);
        words.setMnemonic(KeyEvent.VK_W);
        regex.setMnemonic(KeyEvent.VK_X);
        replaceButton.addActionListener(_ -> replace());
        replaceAllButton.addActionListener(_ -> replaceAll());
        bind(findField, "ENTER", this::next);
        bind(findField, "shift ENTER", this::previous);
        bind(findField, "ESCAPE", this::close);
        bind(replaceField, "ENTER", this::replace);
        bind(replaceField, "ESCAPE", this::close);
        // Edits made while the bar is open are searched again, once the edit is over, unless the bar made them and has
        // searched since.
        document.addListener((_, _, _) -> {
            if (isVisible() && !refreshQueued) {
                refreshQueued = true;
                SwingUtilities.invokeLater(() -> {
                    refreshQueued = false;
                    if (isVisible() && (document.version() != searchedVersion)) {
                        search(false);
                    }
                });
            }
        });
    }

    private void layOut() {
        var at = new GridBagConstraints();
        at.insets = new Insets(0, 2, 0, 2);
        at.fill = GridBagConstraints.HORIZONTAL;
        var findRow = new JPanel(new GridBagLayout());
        at.weightx = 1;
        findField.setColumns(28);
        findField.putClientProperty("JTextField.placeholderText", "Find");
        findRow.add(findField, at);
        at.weightx = 0;
        at.fill = GridBagConstraints.NONE;
        var options = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        options.add(matchCase);
        options.add(words);
        options.add(regex);
        findRow.add(options, at);
        var previous = button(Icons.UP, "Previous match (Shift+Enter)", this::previous);
        var next = button(Icons.DOWN, "Next match (Enter)", this::next);
        findRow.add(previous, at);
        findRow.add(next, at);
        at.weightx = 1;
        at.fill = GridBagConstraints.HORIZONTAL;
        status.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        Theme.follow(status, () -> status.setForeground(statusIsProblem ? Theme.problem() : Theme.hint()));
        findRow.add(status, at);
        at.weightx = 0;
        at.fill = GridBagConstraints.NONE;
        findRow.add(button(Icons.CLOSE, "Close (Escape)", this::close), at);

        at.fill = GridBagConstraints.HORIZONTAL;
        at.weightx = 1;
        replaceField.setColumns(28);
        replaceField.putClientProperty("JTextField.placeholderText", "Replace with");
        replaceRow.add(replaceField, at);
        at.weightx = 0;
        at.fill = GridBagConstraints.NONE;
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.add(replaceButton);
        buttons.add(replaceAllButton);
        replaceRow.add(buttons, at);
        at.weightx = 1;
        replaceRow.add(new JLabel(), at);
        replaceRow.setVisible(false);
        add(findRow, BorderLayout.NORTH);
        add(replaceRow, BorderLayout.SOUTH);
    }

    private static JButton button(Icon icon, String tooltip, Runnable action) {
        var button = new JButton(icon);
        button.setToolTipText(tooltip);
        button.setFocusable(false);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.addActionListener(_ -> action.run());
        return button;
    }

    private static void bind(JTextField field, String key, Runnable action) {
        field.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), key);
        field.getActionMap().put(key, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                action.run();
            }
        });
    }

    static DocumentListener changes(Runnable changed) {
        return new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                changed.run();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                changed.run();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                changed.run();
            }
        };
    }

    /**
     * Shows the bar, with the Replace row when {@code replacing}, and puts the keyboard in the field to find, holding the
     * editor's selection when it is on one line, else what was looked for last. Matches are found from the caret.
     */
    void open(boolean replacing) {
        var wasVisible = isVisible();
        var wasReplacing = wasVisible && replaceRow.isVisible();
        setVisible(true);
        replaceRow.setVisible(replacing || wasReplacing);
        replaceButton.setEnabled(editor.isEditable());
        replaceAllButton.setEnabled(editor.isEditable());
        replaceField.setEnabled(editor.isEditable());
        anchor = editor.selectionStart();
        var start = editor.selectionStart();
        var end = editor.selectionEnd();
        String text = null;
        if (!start.equals(end) && (start.line() == end.line())) {
            text = document.text(start, end);
        } else if (!wasVisible) {
            text = lastQuery;
        }
        if ((text != null) && !text.equals(findField.getText())) {
            // Setting the text searches.
            findField.setText(text);
        } else {
            // A bar just opened, or just given its Replace row, selects the match it would go to or replace first.
            search(!wasVisible || (replacing && !wasReplacing));
        }
        findField.selectAll();
        revalidate();
        SwingUtilities.invokeLater(() -> findField.requestFocusInWindow());
        if (!editor.isEditable() && replaceRow.isVisible()) {
            showStatus("The file is read-only: it can be searched, not changed", true);
        }
    }

    /**
     * Hides the bar and the matches' backgrounds, and gives the keyboard back to the editor.
     */
    void close() {
        setVisible(false);
        editor.setFound(List.of());
        editor.requestFocusInWindow();
    }

    /**
     * Finds the matches again; with {@code select}, selects the first one from where the search started, else keeps the
     * one selected, if any.
     */
    void search(boolean select) {
        searchedVersion = document.version();
        var search = search();
        var problem = search.problem();
        if (problem != null) {
            setMatches(List.of());
            showStatus(problem, true);
            return;
        }
        setMatches(search.find(offsets().text(), LIMIT));
        if (findField.getText().isEmpty()) {
            showStatus(" ", false);
            return;
        }
        if (matches.isEmpty()) {
            showStatus("No matches", true);
            return;
        }
        if (select) {
            var from = offsets.offset(anchor);
            var index = 0;
            for (var i = 0; i < matches.size(); i++) {
                if (matches.get(i).start() >= from) {
                    index = i;
                    break;
                }
            }
            choose(index);
        } else {
            showCount(selectedMatch());
        }
    }

    /**
     * Goes to the next match after the selection or caret, going round to the first after the last.
     */
    void next() {
        go(true);
    }

    /**
     * Goes to the match before the selection or caret, going round to the last before the first.
     */
    void previous() {
        go(false);
    }

    private void go(boolean forward) {
        if (findField.getText().isEmpty()) {
            open(false);
            return;
        }
        search(false);
        if (matches.isEmpty()) {
            return;
        }
        var selected = selectedMatch();
        int index;
        if (selected >= 0) {
            index = selected + (forward ? 1 : -1);
        } else {
            var caret = offsets.offset(editor.caret());
            index = forward ? matches.size() : -1;
            for (var i = 0; i < matches.size(); i++) {
                if (forward && (matches.get(i).start() >= caret)) {
                    index = i;
                    break;
                }
                if (!forward && (matches.get(i).end() <= caret)) {
                    index = i;
                }
            }
        }
        var wrapped = (index < 0) || (index >= matches.size());
        index = Math.floorMod(index, matches.size());
        choose(index);
        if (wrapped && (matches.size() > 1)) {
            showStatus(status.getText() + (forward ? ", from the top" : ", from the bottom"), false);
        }
    }

    /**
     * Replaces the selected match and goes to the next one; with no match selected, goes to the next one first.
     */
    void replace() {
        if (!editor.isEditable()) {
            return;
        }
        search(false);
        var selected = selectedMatch();
        if (selected < 0) {
            next();
            return;
        }
        var match = matches.get(selected);
        String replacement;
        try {
            replacement = search().replacement(offsets.text(), match, replaceField.getText());
        } catch (IllegalArgumentException e) {
            showStatus(e.getMessage(), true);
            return;
        }
        editor.replace(offsets.pos(match.start()), offsets.pos(match.end()), replacement);
        anchor = editor.caret();
        search(true);
    }

    /**
     * Replaces every match, as one change.
     */
    void replaceAll() {
        if (!editor.isEditable()) {
            return;
        }
        search(false);
        TextSearch.Replaced replaced;
        try {
            replaced = search().replaceAll(offsets.text(), replaceField.getText());
        } catch (IllegalArgumentException e) {
            showStatus(e.getMessage(), true);
            return;
        }
        if (replaced == null) {
            showStatus("No matches", true);
            return;
        }
        editor.replace(offsets.pos(replaced.start()), offsets.pos(replaced.end()), replaced.text());
        search(false);
        var count = replaced.count();
        showStatus("Replaced " + count + ((count == 1) ? " match" : " matches"), false);
    }

    private TextSearch search() {
        return new TextSearch(findField.getText(), matchCase.isSelected(), words.isSelected(), regex.isSelected());
    }

    private LineOffsets offsets() {
        if ((offsets == null) || (offsetsVersion != document.version())) {
            offsets = LineOffsets.of(document.lines());
            offsetsVersion = document.version();
        }
        return offsets;
    }

    private void setMatches(List<TextSearch.Match> found) {
        matches = found;
        var ranges = new ArrayList<CodeEditor.Found>(found.size());
        for (var match : found) {
            ranges.add(new CodeEditor.Found(offsets().pos(match.start()), offsets().pos(match.end())));
        }
        editor.setFound(ranges);
    }

    /**
     * The match the editor's selection is, or -1.
     */
    private int selectedMatch() {
        var start = offsets().offset(editor.selectionStart());
        var end = offsets.offset(editor.selectionEnd());
        for (var i = 0; i < matches.size(); i++) {
            if ((matches.get(i).start() == start) && (matches.get(i).end() == end)) {
                return i;
            }
        }
        return -1;
    }

    private void choose(int index) {
        var match = matches.get(index);
        editor.select(offsets.pos(match.start()), offsets.pos(match.end()));
        showCount(index);
    }

    private void showCount(int index) {
        var total = (matches.size() >= LIMIT) ? "more than " + String.format("%,d", LIMIT) : Integer.toString(matches.size());
        var noun = (matches.size() == 1) ? " match" : " matches";
        showStatus((index < 0) ? total + noun : (index + 1) + " of " + total, false);
    }

    private void showStatus(String text, boolean problem) {
        statusIsProblem = problem;
        status.setText(text);
        status.setForeground(problem ? Theme.problem() : Theme.hint());
    }

    JTextField findField() {
        return findField;
    }

    JTextField replaceField() {
        return replaceField;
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

    boolean isReplacing() {
        return replaceRow.isVisible();
    }

    String status() {
        return status.getText();
    }

    boolean statusIsProblem() {
        return statusIsProblem;
    }

    int matchCount() {
        return matches.size();
    }
}
