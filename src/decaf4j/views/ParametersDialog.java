package decaf4j.views;

import decaf4j.database.Dialect;
import decaf4j.database.SqlParameters;
import decaf4j.database.SqlParameters.Kind;
import decaf4j.database.SqlParameters.Value;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;

/**
 * Asks for the values of a statement's parameters ({@code ?} and {@code :name}), as IntelliJ IDEA's Parameters dialog
 * does: one row each, with the value and how it is bound (left to the server, or as text, a number, a boolean, a date,
 * a timestamp or NULL). Values given before for the same names are filled in. Below, the statement as it will run, with
 * the values shown as literals.
 */
final class ParametersDialog extends JDialog {

    private final List<String> names;
    private final String[] texts;
    private final Kind[] kinds;
    private final JTable table;
    private final JTextArea preview = new JTextArea(5, 60);
    private final SqlParameters parameters;
    private final Dialect dialect;
    private List<Value> result;

    ParametersDialog(Component owner, SqlParameters parameters, Dialect dialect, Map<String, Value> remembered) {
        super(SwingUtilities.getWindowAncestor(owner), "Parameters", ModalityType.APPLICATION_MODAL);
        this.parameters = parameters;
        this.dialect = dialect;
        names = parameters.names();
        texts = new String[names.size()];
        kinds = new Kind[names.size()];
        for (var i = 0; i < names.size(); i++) {
            var known = remembered.get(names.get(i));
            texts[i] = (known == null) ? "" : known.text();
            kinds[i] = (known == null) ? Kind.AUTO : known.kind();
        }
        table = new JTable(new Model());
        table.setRowHeight(table.getRowHeight() + 6);
        table.putClientProperty("terminateEditOnFocusLost", true);
        table.setSurrendersFocusOnKeystroke(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(140);
        table.getColumnModel().getColumn(1).setPreferredWidth(320);
        table.getColumnModel().getColumn(2).setPreferredWidth(110);
        table.getColumnModel().getColumn(2).setCellEditor(new DefaultCellEditor(new JComboBox<>(Kind.values())));
        var scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(600, Math.min(320, 40 + names.size() * table.getRowHeight())));

        preview.setEditable(false);
        preview.setLineWrap(true);
        Theme.followEditorFont(preview);
        var previewPanel = new JPanel(new BorderLayout());
        previewPanel.add(new JLabel("Runs as:"), BorderLayout.NORTH);
        previewPanel.add(new JScrollPane(preview), BorderLayout.CENTER);
        previewPanel.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));

        var body = new JPanel(new BorderLayout());
        body.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));
        body.add(scroll, BorderLayout.CENTER);
        body.add(previewPanel, BorderLayout.SOUTH);

        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var hint = new JLabel("Auto lets the server read text as the type the place needs. ");
        hint.setForeground(Theme.hint());
        var ok = new JButton("Execute");
        var cancel = new JButton("Cancel");
        ok.addActionListener(_ -> accept());
        cancel.addActionListener(_ -> dispose());
        bottom.add(hint);
        bottom.add(ok);
        bottom.add(cancel);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        add(body, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        updatePreview();
        pack();
        setLocationRelativeTo(owner);
        SwingUtilities.invokeLater(() -> {
            if (!names.isEmpty()) {
                table.changeSelection(0, 1, false, false);
                table.editCellAt(0, 1);
                if (table.getEditorComponent() != null) {
                    table.getEditorComponent().requestFocusInWindow();
                }
            }
        });
    }

    /**
     * Asks for the values, in the order of {@link SqlParameters#names()}; null when the user gave up.
     */
    static List<Value> ask(Component owner, SqlParameters parameters, Dialect dialect, Map<String, Value> remembered) {
        var dialog = new ParametersDialog(owner, parameters, dialect, remembered);
        dialog.setVisible(true);
        return dialog.result;
    }

    List<Value> values() {
        var values = new ArrayList<Value>();
        for (var i = 0; i < names.size(); i++) {
            values.add(new Value(texts[i], kinds[i]));
        }
        return values;
    }

    /**
     * The values by name, to remember for next time.
     */
    static Map<String, Value> byName(List<String> names, List<Value> values) {
        var map = new LinkedHashMap<String, Value>();
        for (var i = 0; i < names.size(); i++) {
            map.put(names.get(i), values.get(i));
        }
        return map;
    }

    JTable table() {
        return table;
    }

    String preview() {
        return preview.getText();
    }

    void accept() {
        if (table.isEditing()) {
            table.getCellEditor().stopCellEditing();
        }
        result = values();
        dispose();
    }

    private void updatePreview() {
        preview.setText(parameters.shown(values(), dialect));
        preview.setCaretPosition(0);
    }

    /**
     * Identity class: a Swing table model, which tables tell apart by identity.
     */
    private final class Model extends AbstractTableModel {

        @Override
        public int getRowCount() {
            return names.size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> "Parameter";
                case 1 -> "Value";
                default -> "Type";
            };
        }

        @Override
        public Object getValueAt(int row, int column) {
            return switch (column) {
                case 0 -> names.get(row).startsWith("?") ? names.get(row) : ":" + names.get(row);
                case 1 -> texts[row];
                default -> kinds[row];
            };
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column > 0;
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            if (column == 1) {
                texts[row] = (value == null) ? "" : value.toString();
                if ((kinds[row] == Kind.NULL) && !texts[row].isEmpty()) {
                    kinds[row] = Kind.AUTO;
                    fireTableCellUpdated(row, 2);
                }
            } else if ((column == 2) && (value instanceof Kind kind)) {
                kinds[row] = kind;
            }
            updatePreview();
        }
    }
}
