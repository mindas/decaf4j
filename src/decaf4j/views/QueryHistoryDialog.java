package decaf4j.views;

import decaf4j.database.QueryHistory;
import decaf4j.database.QueryHistory.Entry;
import decaf4j.views.RowTable.Column;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * The statements run in the project, newest first, as IntelliJ IDEA's console history (Ctrl+Alt+E) shows them: a filter,
 * the list with when each ran, on which connection, how long it took and what it came to, and the chosen statement in
 * full. Enter or a double-click puts the statement in the console.
 */
final class QueryHistoryDialog extends JDialog {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final QueryHistory history;
    private final JTextField filter = new JTextField(30);
    private final RowTable<Entry> table;
    private final JTextArea preview = new JTextArea(8, 70);
    private String chosen;

    QueryHistoryDialog(Component owner, QueryHistory history) {
        super(SwingUtilities.getWindowAncestor(owner), "Query History", ModalityType.APPLICATION_MODAL);
        this.history = history;
        table = new RowTable<>(List.of(
            new Column<Entry>("When", entry -> TIME.format(entry.time()), 140),
            new Column<Entry>("Connection", Entry::profileName, 130),
            new Column<Entry>("Statement", entry -> oneLine(entry.statement()), 0),
            new Column<Entry>("Took", entry -> entry.millis() + " ms", 70),
            new Column<Entry>("Came to", entry -> (entry.failed() ? "✗ " : "") + entry.outcome(), 180)
        ));
        table.onActivate(entry -> choose());
        table.getSelectionModel().addListSelectionListener(_ -> {
            var entry = table.selected();
            preview.setText((entry == null) ? "" : entry.statement());
            preview.setCaretPosition(0);
        });
        preview.setEditable(false);
        Theme.followEditorFont(preview);
        Theme.followEditorFont(table);
        filter.putClientProperty("JTextField.placeholderText", "Filter statements");
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                refilter();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                refilter();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                refilter();
            }
        });
        // Up and Down in the filter move through the list, as in IntelliJ IDEA's popups.
        filter.getInputMap().put(KeyStroke.getKeyStroke("DOWN"), "decaf4j.down");
        filter.getInputMap().put(KeyStroke.getKeyStroke("UP"), "decaf4j.up");
        filter.getActionMap().put("decaf4j.down", action(() -> move(1)));
        filter.getActionMap().put("decaf4j.up", action(() -> move(-1)));
        filter.addActionListener(_ -> choose());

        var top = new JPanel(new BorderLayout());
        top.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
        top.add(filter, BorderLayout.CENTER);
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), new JScrollPane(preview));
        split.setResizeWeight(0.65);
        split.setPreferredSize(new Dimension(900, 520));
        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var insert = new JButton("Insert into Console");
        insert.addActionListener(_ -> choose());
        var copy = new JButton("Copy");
        copy.addActionListener(_ -> {
            var entry = table.selected();
            if (entry != null) {
                var selection = new StringSelection(entry.statement());
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, selection);
            }
        });
        var close = new JButton("Close");
        close.addActionListener(_ -> dispose());
        bottom.add(insert);
        bottom.add(copy);
        bottom.add(close);
        add(top, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        getRootPane().registerKeyboardAction(_ -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JPanel.WHEN_IN_FOCUSED_WINDOW);
        refilter();
        pack();
        setLocationRelativeTo(owner);
    }

    /**
     * Shows the history and gives the statement chosen to insert, or null.
     */
    static String choose(Component owner, QueryHistory history) {
        var dialog = new QueryHistoryDialog(owner, history);
        dialog.setVisible(true);
        return dialog.chosen;
    }

    private static Action action(Runnable run) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                run.run();
            }
        };
    }

    private void move(int by) {
        var count = table.getRowCount();
        if (count == 0) {
            return;
        }
        var row = Math.max(0, Math.min(count - 1, table.getSelectedRow() + by));
        table.setRowSelectionInterval(row, row);
        table.scrollRectToVisible(table.getCellRect(row, 0, true));
    }

    void refilter() {
        table.setRows(history.matching(filter.getText()));
        if ((table.getRowCount() > 0) && (table.getSelectedRow() < 0)) {
            table.setRowSelectionInterval(0, 0);
        }
    }

    void choose() {
        var entry = table.selected();
        if (entry != null) {
            chosen = entry.statement();
            dispose();
        }
    }

    JTextField filter() {
        return filter;
    }

    RowTable<Entry> table() {
        return table;
    }

    String chosen() {
        return chosen;
    }

    private static String oneLine(String statement) {
        var text = statement.strip().replaceAll("\\s+", " ");
        return (text.length() > 200) ? text.substring(0, 200) + "…" : text;
    }
}
