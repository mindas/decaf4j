package decaf4j.views;

import decaf4j.database.QueryResult;
import decaf4j.models.JsonData;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import jdk.incubator.json.Json;

/**
 * One value of a result in a window of its own, whole: long text with its line breaks, JSON laid out with
 * indentation (or as the server wrote it), binary as hexadecimal, NULL said as such.
 */
final class ValueViewer {

    private ValueViewer() {
    }

    static void show(Component owner, String title, Object value) {
        var raw = QueryResult.format(value, "NULL");
        var pretty = pretty(value, raw);
        var text = new JTextArea(pretty);
        text.setEditable(false);
        text.setLineWrap(false);
        text.setCaretPosition(0);
        Theme.followEditorFont(text);
        var scroll = new JScrollPane(text);
        scroll.setPreferredSize(new Dimension(720, 420));
        var window = SwingUtilities.getWindowAncestor(owner);
        var dialog = new JDialog(window, title);
        var wrap = new JCheckBox("Wrap lines");
        wrap.addActionListener(_ -> text.setLineWrap(wrap.isSelected()));
        var laidOut = new JCheckBox("Lay out JSON", !pretty.equals(raw));
        laidOut.setVisible(!pretty.equals(raw));
        laidOut.addActionListener(_ -> {
            text.setText(laidOut.isSelected() ? pretty : raw);
            text.setCaretPosition(0);
        });
        var copy = new JButton("Copy");
        copy.addActionListener(_ -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text.getText()), null));
        var close = new JButton("Close");
        close.addActionListener(_ -> dialog.dispose());
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(wrap);
        buttons.add(laidOut);
        buttons.add(copy);
        buttons.add(close);
        var content = new JPanel(new BorderLayout());
        content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        content.add(scroll, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.getRootPane().setDefaultButton(close);
        DiffFrame.bindKey(dialog.getRootPane(), "ESCAPE", dialog::dispose);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    /**
     * The value laid out when it is JSON (an object or array), else as it is.
     */
    static String pretty(Object value, String raw) {
        if (value instanceof String text) {
            var trimmed = text.strip();
            if ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
                try {
                    return Json.toDisplayString(JsonData.parse(trimmed), "  ");
                } catch (IllegalArgumentException _) {
                    return raw;
                }
            }
        }
        return raw;
    }
}
