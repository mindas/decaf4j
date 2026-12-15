package decaf4j.views;

import decaf4j.analysis.ChangeSignature;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

/**
 * Change Signature's dialog, as IntelliJ IDEA's: the method's name and return type, and a table of its parameters, each
 * a type, a name and, for a new one, the value calls pass for it, which can be added, removed and moved; a preview of
 * the signature follows what is typed.
 */
final class ChangeSignatureDialog extends JDialog {

    /**
     * A parameter row: where it was in the old list (-1 for a new one), its type, name and the value calls pass.
     */
    private static final class Row {

        final int oldIndex;
        String type;
        String name;
        String defaultValue;

        Row(int oldIndex, String type, String name, String defaultValue) {
            this.oldIndex = oldIndex;
            this.type = type;
            this.name = name;
            this.defaultValue = defaultValue;
        }
    }

    private final ChangeSignature.Current current;
    private final List<Row> rows = new ArrayList<>();
    private final JTextField name = new JTextField(20);
    private final JTextField returnType = new JTextField(14);
    private final JTextArea preview = new JTextArea(3, 50);
    private final ParameterModel model = new ParameterModel();
    private final JTable table = new JTable(model);
    private ChangeSignature.Spec answer;

    ChangeSignatureDialog(Window owner, ChangeSignature.Current current) {
        super(owner, "Change Signature", ModalityType.APPLICATION_MODAL);
        this.current = current;
        for (var i = 0; i < current.parameters().size(); i++) {
            var parameter = current.parameters().get(i);
            rows.add(new Row(i, parameter.type(), parameter.name(), ""));
        }
        name.setText(current.name());
        name.setEditable(!current.constructor());
        returnType.setText(current.returnType());
        returnType.setEditable(!current.constructor());

        var top = new JPanel(new GridBagLayout());
        var at = new GridBagConstraints();
        at.insets = new Insets(2, 4, 2, 4);
        at.anchor = GridBagConstraints.WEST;
        if (!current.constructor()) {
            top.add(new JLabel("Return type:"), at);
            top.add(new JLabel("Name:"), at);
            at.gridy = 1;
            top.add(returnType, at);
            at.weightx = 1;
            at.fill = GridBagConstraints.HORIZONTAL;
            top.add(name, at);
        } else {
            top.add(new JLabel("Constructor " + current.name()), at);
        }

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(table.getRowHeight() + 4);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        var buttons = new JPanel();
        buttons.setLayout(new BoxLayout(buttons, BoxLayout.Y_AXIS));
        buttons.add(button("Add", this::add));
        buttons.add(button("Remove", this::remove));
        buttons.add(button("Move Up", () -> move(-1)));
        buttons.add(button("Move Down", () -> move(1)));
        buttons.add(Box.createVerticalGlue());
        var parameters = new JPanel(new BorderLayout(4, 0));
        parameters.setBorder(BorderFactory.createTitledBorder("Parameters"));
        parameters.add(new JScrollPane(table), BorderLayout.CENTER);
        parameters.add(buttons, BorderLayout.EAST);

        preview.setEditable(false);
        preview.setLineWrap(true);
        preview.setWrapStyleWord(true);
        var previewPanel = new JPanel(new BorderLayout());
        previewPanel.setBorder(BorderFactory.createTitledBorder("Signature Preview"));
        previewPanel.add(new JScrollPane(preview), BorderLayout.CENTER);

        var ok = new JButton("Refactor");
        ok.addActionListener(_ -> finish());
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        bottom.add(ok);
        bottom.add(cancel);

        var content = new JPanel(new BorderLayout(0, 6));
        content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        content.add(top, BorderLayout.NORTH);
        var middle = new JPanel(new BorderLayout(0, 6));
        middle.add(parameters, BorderLayout.CENTER);
        middle.add(previewPanel, BorderLayout.SOUTH);
        content.add(middle, BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        var follow = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updatePreview();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updatePreview();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                updatePreview();
            }
        };
        name.getDocument().addDocumentListener(follow);
        returnType.getDocument().addDocumentListener(follow);
        model.addTableModelListener(_ -> updatePreview());
        updatePreview();
        pack();
        setLocationRelativeTo(owner);
    }

    /**
     * Shows the dialog and waits; the new signature, or null when cancelled.
     */
    ChangeSignature.Spec ask() {
        setVisible(true);
        return answer;
    }

    private static JButton button(String label, Runnable action) {
        var button = new JButton(label);
        button.setAlignmentX(0);
        button.setMaximumSize(new Dimension(Integer.MAX_VALUE, button.getPreferredSize().height));
        button.addActionListener(_ -> action.run());
        return button;
    }

    private void add() {
        stopEditing();
        rows.add(new Row(-1, "Object", "parameter" + (rows.size() + 1), "null"));
        model.fireTableDataChanged();
        table.setRowSelectionInterval(rows.size() - 1, rows.size() - 1);
        table.editCellAt(rows.size() - 1, 0);
    }

    private void remove() {
        stopEditing();
        var row = table.getSelectedRow();
        if (row < 0) {
            return;
        }
        rows.remove(row);
        model.fireTableDataChanged();
        if (!rows.isEmpty()) {
            var next = Math.min(row, rows.size() - 1);
            table.setRowSelectionInterval(next, next);
        }
    }

    private void move(int by) {
        stopEditing();
        var row = table.getSelectedRow();
        var to = row + by;
        if ((row < 0) || (to < 0) || (to >= rows.size())) {
            return;
        }
        rows.add(to, rows.remove(row));
        model.fireTableDataChanged();
        table.setRowSelectionInterval(to, to);
    }

    private void stopEditing() {
        if (table.isEditing()) {
            table.getCellEditor().stopCellEditing();
        }
    }

    private void updatePreview() {
        var parameters = new ArrayList<String>();
        for (var row : rows) {
            parameters.add(row.type.strip() + " " + row.name.strip());
        }
        var head = current.constructor() ? current.name() : returnType.getText().strip() + " " + name.getText().strip();
        preview.setText(head + "(" + String.join(", ", parameters) + ")");
    }

    private void finish() {
        stopEditing();
        var parameters = new ArrayList<ChangeSignature.NewParameter>();
        for (var row : rows) {
            var value = (row.oldIndex >= 0) ? null : row.defaultValue.strip();
            parameters.add(new ChangeSignature.NewParameter(row.oldIndex, row.type.strip(), row.name.strip(), value));
        }
        answer = new ChangeSignature.Spec(name.getText().strip(), returnType.getText().strip(), parameters);
        dispose();
    }

    /**
     * The parameters as a table: type, name and the value calls pass, which only a new parameter has.
     */
    private final class ParameterModel extends AbstractTableModel {

        private static final List<String> COLUMNS = List.of("Type", "Name", "Default Value");

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.size();
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS.get(column);
        }

        @Override
        public Object getValueAt(int row, int column) {
            var at = rows.get(row);
            return switch (column) {
                case 0 -> at.type;
                case 1 -> at.name;
                default -> at.defaultValue;
            };
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return (column < 2) || (rows.get(row).oldIndex < 0);
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            var at = rows.get(row);
            var text = String.valueOf(value);
            switch (column) {
                case 0 -> at.type = text;
                case 1 -> at.name = text;
                default -> at.defaultValue = text;
            }
            fireTableRowsUpdated(row, row);
        }
    }
}
