package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.models.LineTarget;
import decaf4j.models.Pos;
import java.awt.BorderLayout;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;

/**
 * Navigate › Go to Line: a field for a line number, or a line and column as {@code 12:5}, that starts with the caret's.
 * Enter goes there, Escape or a click elsewhere closes. Text that is not a line number is said so below the field, and
 * the popup stays open to correct it.
 */
final class GoToLinePopup extends JDialog {

    private final JTextField field = new JTextField(16);
    private final JLabel hint = new JLabel();
    private final int lineCount;
    private final Consumer<Pos> go;

    /**
     * A popup for an editor whose caret is at {@code caret}, in a document of {@code lineCount} lines; {@code go} gets
     * the position chosen, counted from 0.
     */
    GoToLinePopup(Window owner, Pos caret, int lineCount, Consumer<Pos> go) {
        super(owner, "Go to Line", ModalityType.MODELESS);
        this.lineCount = lineCount;
        this.go = go;
        setUndecorated(true);
        layOut();
        field.setText((caret.line() + 1) + ":" + (caret.column() + 1));
        field.selectAll();
        showHint();
        field.addActionListener(_ -> go());
        field.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        field.getActionMap().put("close", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                dispose();
            }
        });
        addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent event) {
                // Clicking elsewhere closes it, as a popup.
                dispose();
            }
        });
        pack();
        if (owner != null) {
            setLocation(owner.getX() + ((owner.getWidth() - getWidth()) / 2), owner.getY() + (owner.getHeight() / 8));
        }
    }

    void ask() {
        setVisible(true);
        field.requestFocusInWindow();
    }

    JTextField field() {
        return field;
    }

    String hint() {
        return hint.getText();
    }

    private void layOut() {
        var title = new JLabel("Go to Line");
        title.putClientProperty(FlatClientProperties.STYLE_CLASS, "h4");
        var content = new JPanel(new BorderLayout(0, 6));
        content.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.hint()),
            BorderFactory.createEmptyBorder(8, 10, 8, 10)
        ));
        content.add(title, BorderLayout.NORTH);
        content.add(field, BorderLayout.CENTER);
        content.add(hint, BorderLayout.SOUTH);
        setContentPane(content);
    }

    private void showHint() {
        hint.setText("Line, or line:column (1–%,d)".formatted(lineCount));
        hint.setForeground(Theme.hint());
    }

    /**
     * Goes to the line typed and closes, or says why it cannot.
     */
    private void go() {
        var target = LineTarget.parse(field.getText(), lineCount);
        if (target == null) {
            hint.setText("Not a line number: type a line, such as 12, or a line and column, such as 12:5");
            hint.setForeground(Theme.problem());
            pack();
            return;
        }
        dispose();
        go.accept(target);
    }
}
