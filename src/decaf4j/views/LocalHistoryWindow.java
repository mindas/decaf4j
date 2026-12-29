package decaf4j.views;

import decaf4j.diff.WhitespaceMode;
import decaf4j.history.ProjectHistory.Difference;
import decaf4j.history.ProjectHistory.Moment;
import decaf4j.views.DiffFrame.Sides;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * The local history of a file, of some lines of it, or of a folder: its versions on the left, newest first, with what led
 * to each and the labels between them; on the right how the one chosen differs from the files now, or, as the box over it
 * says, from what was before it. For a folder the files that differ are listed over the differences of the one chosen.
 * What was before can be put back: a difference at a time by the arrows between the sides, a file, or everything; and what
 * a change did can be undone, keeping what came after it.
 */
final class LocalHistoryWindow extends JFrame {

    /**
     * What a version is compared with.
     */
    enum Comparison {
        NOW("Compare with now"),
        BEFORE("What the change did");

        private final String label;

        Comparison(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * A file that differs, and how.
     */
    value record FileRow(Path file, Difference difference) {
    }

    /**
     * What the window asks of the project's history; answers come on the event dispatch thread.
     */
    interface Actions {

        void versions(Consumer<List<Moment>> answer);

        /**
         * The files that differ between a version and now, or what was before it.
         */
        void files(Moment version, Comparison comparison, Consumer<Map<Path, Difference>> answer);

        /**
         * The two sides to show of a file, for a version compared with now, or with what was before it.
         */
        void sides(Path file, Moment version, Comparison comparison, Consumer<Sides> answer);

        /**
         * Puts files back as they were at a version, asking first; {@code done} runs once they are.
         */
        void putBack(Moment version, List<FileRow> files, Runnable done);

        /**
         * Undoes what the changes that led to a version did to files, keeping later changes; {@code done} runs then.
         */
        void undo(Moment version, Runnable done);

        void putLabel(Runnable done);

        /**
         * A path as the project shows it.
         */
        String shorten(Path file);
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH);
    private static final String DIFF_CARD = "diff";
    private static final String NOTHING_CARD = "nothing";

    /**
     * The file, or the folder.
     */
    private final Path at;
    private final boolean isFolder;
    private final Actions actions;
    private final RowTable<Moment> versions;
    private final RowTable<FileRow> files;
    private final JComboBox<Comparison> comparison = new JComboBox<>(Comparison.values());
    private final JTextField filter = new JTextField(14);
    private final JButton putBack;
    private final JButton undo;
    private final JLabel summary = new JLabel(" ");
    private final CardLayout cards = new CardLayout();
    private final JPanel right = new JPanel(cards);
    private final JLabel nothing = new JLabel("", SwingConstants.CENTER);
    private DiffBody body;
    private List<Moment> all = List.of();

    /**
     * Counts what was asked, so that an answer to something asked before is dropped.
     */
    private int asked;

    LocalHistoryWindow(Path at, boolean isFolder, String title, Actions actions) {
        super("Local History: " + title + " — decaf4j", Windows.configuration());
        this.at = at;
        this.isFolder = isFolder;
        this.actions = actions;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setIconImages(Logo.icons());
        var columns = new ArrayList<RowTable.Column<Moment>>();
        columns.add(new RowTable.Column<>("Time", version -> time(version.time()), 105));
        columns.add(new RowTable.Column<>("What happened", Moment::title, 0));
        if (isFolder) {
            columns.add(new RowTable.Column<>("Files", version -> version.isLabel() ? "" : version.files(), 45));
        }
        versions = new RowTable<>(columns);
        versions.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        versions.getColumnModel().getColumn(1).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table,
                                                           Object value,
                                                           boolean selected,
                                                           boolean focused,
                                                           int row,
                                                           int column) {
                super.getTableCellRendererComponent(table, value, selected, focused, row, column);
                var version = versions.rows().get(row);
                setIcon(version.isLabel() ? Icons.COMMIT : null);
                setFont(getFont().deriveFont(version.isLabel() ? Font.BOLD : Font.PLAIN));
                setToolTipText(version.title());
                return this;
            }
        });
        files = new RowTable<>(List.of(
            new RowTable.Column<>("", row -> letter(row.difference()), 30),
            new RowTable.Column<>("File", row -> actions.shorten(row.file()), 0)
        ));
        putBack = DiffFrame.button("Put Back", "Put back what is selected as it was at this version", this::putBack);
        putBack.setIcon(Icons.REVERT);
        undo = DiffFrame.button("Undo This Change", "Take back what this change did, keeping what came after it", this::undo);
        Runnable putLabel = () -> actions.putLabel(this::reload);
        var label = DiffFrame.button("Put Label…", "Give how the project is now a name in its history", putLabel);
        var tools = new JToolBar();
        tools.setFloatable(false);
        tools.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
        comparison.setMaximumSize(comparison.getPreferredSize());
        filter.setMaximumSize(filter.getPreferredSize());
        filter.putClientProperty("JTextField.placeholderText", "Filter by what happened");
        tools.add(filter);
        tools.addSeparator();
        tools.add(comparison);
        tools.addSeparator();
        tools.add(putBack);
        tools.add(undo);
        tools.add(label);
        tools.addSeparator();
        tools.add(summary);

        versions.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                versionChosen();
            }
        });
        files.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                fileChosen();
            }
        });
        comparison.addActionListener(_ -> versionChosen());
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                showVersions();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                showVersions();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                // Only its style.
            }
        });
        nothing.setForeground(Theme.hint());
        right.add(nothing, NOTHING_CARD);
        var list = scroll(versions);
        Component side = right;
        if (isFolder) {
            var stacked = new JSplitPane(JSplitPane.VERTICAL_SPLIT, scroll(files), right);
            stacked.setDividerLocation(190);
            stacked.setBorder(BorderFactory.createEmptyBorder());
            side = stacked;
        }
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, list, side);
        split.setDividerLocation(370);
        split.setBorder(BorderFactory.createEmptyBorder());
        add(tools, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        var keys = new EnumMap<IdeAction, Runnable>(IdeAction.class);
        keys.put(IdeAction.NEXT_CHANGE, () -> step(true));
        keys.put(IdeAction.PREVIOUS_CHANGE, () -> step(false));
        keys.put(IdeAction.CLOSE_DIFF, this::dispose);
        keys.put(IdeAction.SAVE, () -> {
            if (body != null) {
                body.save();
            }
        });
        DiffFrame.bindActions(getRootPane(), keys);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                showBody(null);
            }
        });
        setSize(1400, 860);
        Windows.centreOnOpener(this);
        say("Reading the local history…");
        reload();
    }

    private static JScrollPane scroll(Component view) {
        var scroll = new JScrollPane(view);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        return scroll;
    }

    /**
     * Reads the versions again, as after something was put back, and chooses the newest that is not how things are now.
     */
    private void reload() {
        actions.versions(found -> {
            all = found;
            showVersions();
            if (all.isEmpty()) {
                say("There is nothing in the local history of this yet");
            }
        });
    }

    private void showVersions() {
        var wanted = filter.getText().strip().toLowerCase(Locale.ROOT);
        var before = versions.selected();
        versions.setRows(all.stream().filter(version -> version.title().toLowerCase(Locale.ROOT).contains(wanted)).toList());
        if (!versions.rows().isEmpty() && (versions.selected() == null)) {
            // The newest is how the files are now: the one before it is the first with something to see.
            var first = (comparison() == Comparison.NOW) && (versions.rows().size() > 1) ? 1 : 0;
            versions.setRowSelectionInterval(first, first);
        } else if ((before != null) && before.equals(versions.selected())) {
            versionChosen();
        }
    }

    private Comparison comparison() {
        return (Comparison) comparison.getSelectedItem();
    }

    private void versionChosen() {
        var version = versions.selected();
        var mine = ++asked;
        undo.setEnabled((version != null) && !version.isLabel());
        putBack.setEnabled(version != null);
        if (version == null) {
            return;
        }
        if (!isFolder) {
            actions.sides(at, version, comparison(), sides -> {
                if (mine == asked) {
                    showSides(sides);
                }
            });
            return;
        }
        actions.files(version, comparison(), found -> {
            if (mine != asked) {
                return;
            }
            var rows = found.entrySet().stream().map(entry -> new FileRow(entry.getKey(), entry.getValue())).toList();
            files.setRows(rows);
            summary.setText(rows.isEmpty() ? "No files differ" : rows.size() + ((rows.size() == 1) ? " file differs" : " files differ"));
            putBack.setEnabled(!rows.isEmpty() && (comparison() == Comparison.NOW));
            if (rows.isEmpty()) {
                say("The files are as they were then");
            } else if (files.selected() == null) {
                files.setRowSelectionInterval(0, 0);
            } else {
                fileChosen();
            }
        });
    }

    private void fileChosen() {
        var row = files.selected();
        var version = versions.selected();
        if ((row == null) || (version == null)) {
            return;
        }
        var mine = ++asked;
        actions.sides(row.file(), version, comparison(), sides -> {
            if (mine == asked) {
                showSides(sides);
            }
        });
    }

    private void showSides(Sides sides) {
        if (!isDisplayable()) {
            return;
        }
        if (sides == null) {
            say("What it held is not kept: it is binary, or very large");
            return;
        }
        showBody(new DiffBody(sides.left(), sides.right(), WhitespaceMode.EXACT, comparison() == Comparison.NOW));
        if (!body.diff().hunks().isEmpty()) {
            body.goTo(0);
        }
    }

    /**
     * Shows a comparison in place of the one shown; none for null.
     */
    private void showBody(DiffBody shown) {
        if (body != null) {
            body.release();
            right.remove(body);
        }
        body = shown;
        if (shown != null) {
            shown.onChange(this::updateSummary);
            right.add(shown, DIFF_CARD);
            cards.show(right, DIFF_CARD);
            updateSummary();
        }
    }

    private void updateSummary() {
        var count = body.diff().hunks().size();
        var text = (count == 0) ? "No differences" : count + ((count == 1) ? " difference" : " differences");
        summary.setText(isFolder ? files.rows().size() + " files, " + text + " in this one" : text);
        if (!isFolder) {
            putBack.setEnabled((count > 0) && (comparison() == Comparison.NOW));
        }
    }

    private void say(String text) {
        showBody(null);
        nothing.setText(text);
        cards.show(right, NOTHING_CARD);
    }

    private void step(boolean forward) {
        if (body == null) {
            return;
        }
        var index = forward ? body.nextAfterCaret() : body.previousBeforeCaret();
        if (index >= 0) {
            body.goTo(index);
        }
    }

    private void putBack() {
        var version = versions.selected();
        if (version == null) {
            return;
        }
        // Of a folder the files selected, when more than the one shown at first are, else all.
        var chosen = isFolder ? files.selectedAll() : List.of(new FileRow(at, Difference.CHANGED));
        actions.putBack(version, (isFolder && (chosen.size() < 2)) ? files.rows() : chosen, this::reload);
    }

    private void undo() {
        if ((versions.selected() != null) && !versions.selected().isLabel()) {
            actions.undo(versions.selected(), this::reload);
        }
    }

    private static String letter(Difference difference) {
        return switch (difference) {
            case ADDED -> "A";
            case CHANGED -> "M";
            case DELETED -> "D";
        };
    }

    /**
     * When something happened, as people say it: the time today, with the day before.
     */
    static String time(long millis) {
        var when = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault());
        var today = LocalDate.now(ZoneId.systemDefault());
        if (when.toLocalDate().equals(today)) {
            return TIME.format(when);
        }
        return when.toLocalDate().equals(today.minusDays(1)) ? "Yesterday " + TIME.format(when).substring(0, 5) : DAY.format(when);
    }

    RowTable<Moment> versionTable() {
        return versions;
    }

    RowTable<FileRow> fileTable() {
        return files;
    }

    JComboBox<Comparison> comparisonBox() {
        return comparison;
    }

    JButton putBackButton() {
        return putBack;
    }

    JButton undoButton() {
        return undo;
    }

    DiffBody body() {
        return body;
    }
}
