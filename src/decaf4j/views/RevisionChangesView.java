package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.git.ChangedFile;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

/**
 * The files that differ between two revisions, such as a commit and its parent, under a heading that says which.
 * Double-click, Enter or Ctrl+D (IntelliJ's Show Diff) opens a file's diff. Shown in a window of its own, or in the git panel's Commit tab.
 */
final class RevisionChangesView extends JPanel {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * The two revisions the files are listed between, and what to call them in a diff; {@code from} is null for
     * nothing, as before a root commit.
     */
    private value record Sides(String from, String to, String fromLabel, String toLabel) {
    }

    /**
     * IntelliJ's key for Show Diff in its lists of changes.
     */
    static final String SHOW_DIFF = "ctrl D";

    private final JLabel header = new JLabel();
    private final RowTable<ChangedFile> table;
    private Sides sides;

    /**
     * Opens the diff of {@code file}, one of {@code files}, between two revisions ({@code to} null for the working tree).
     */
    interface DiffOpener {
        void open(List<ChangedFile> files, ChangedFile file, String from, String to, String fromLabel, String toLabel);
    }

    RevisionChangesView(GitActions actions) {
        this(actions::showFileDiff);
    }

    RevisionChangesView(DiffOpener opener) {
        super(new BorderLayout());
        table = new RowTable<>(List.of(
            new RowTable.Column<>("", file -> Character.toString(file.status()), 30),
            new RowTable.Column<>("File", RevisionChangesView::describe, 0)
        ));
        table.onActivate(file -> opener.open(table.rows(), file, sides.from(), sides.to(), sides.fromLabel(), sides.toLabel()));
        table.activateAlsoOn(SHOW_DIFF);
        header.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        add(header, BorderLayout.NORTH);
        var scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(scroll, BorderLayout.CENTER);
    }

    /**
     * Lists {@code files}, which differ between {@code from} and {@code to}, under {@code title} and, unless it is
     * null, {@code details} (HTML).
     */
    void show(String title, String details, List<ChangedFile> files, String from, String to, String fromLabel, String toLabel) {
        sides = new Sides(from, to, fromLabel, toLabel);
        var text = new StringBuilder("<html><b>").append(HTML.escape(title)).append("</b><br>");
        if (details != null) {
            text.append(details).append("<br><br>");
        }
        text.append(GitActions.count(files.size(), "changed file"))
            .append(": ")
            .append(HTML.escape(fromLabel))
            .append(" → ")
            .append(HTML.escape(toLabel))
            .append(". Double-click a file to see its changes.</html>");
        header.setText(text.toString());
        table.setRows(files);
        if (!files.isEmpty()) {
            table.setRowSelectionInterval(0, 0);
        }
    }

    /**
     * The heading's text, for tests.
     */
    String headerText() {
        return header.getText();
    }

    /**
     * The table of files, for tests.
     */
    JComponent filesTable() {
        return table;
    }

    /**
     * The files listed, as their rows read, for tests.
     */
    List<String> fileLabels() {
        var labels = new ArrayList<String>();
        for (var row = 0; row < table.getRowCount(); row++) {
            labels.add(table.getValueAt(row, 1).toString());
        }
        return labels;
    }

    private static String describe(ChangedFile file) {
        return (file.oldPath() == null) ? file.path() : file.path() + "   ← " + file.oldPath();
    }
}
