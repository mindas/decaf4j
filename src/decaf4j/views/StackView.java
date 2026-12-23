package decaf4j.views;

import decaf4j.profile.StackLine;
import java.awt.BorderLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;

/**
 * A thread's stack, under a line about the thread. Double-click or Enter opens a frame's line in the editor.
 */
final class StackView extends JPanel {

    private final JLabel heading = new JLabel(" ");
    private final RowTable<StackLine> table = new RowTable<>(List.of(new RowTable.Column<>("Stack", StackLine::toString, 0)));

    StackView(Consumer<StackLine> open) {
        super(new BorderLayout());
        heading.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        table.setTableHeader(null);
        Theme.follow(table, () -> table.setFont(Theme.editorFont()));
        table.onActivate(open);
        table.onMenu(() -> {
            var menu = new JPopupMenu();
            var source = new JMenuItem("Open Source");
            source.addActionListener(_ -> open.accept(table.selected()));
            menu.add(source);
            var copy = new JMenuItem("Copy Stack", Icons.COPY);
            copy.addActionListener(_ -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text()), null));
            menu.add(copy);
            return menu;
        });
        add(heading, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
    }

    void show(String about, List<StackLine> stack) {
        heading.setText(about.isEmpty() ? " " : about);
        if (!stack.equals(table.rows())) {
            table.setRows(stack);
        }
    }

    String heading() {
        return heading.getText();
    }

    List<StackLine> stack() {
        return table.rows();
    }

    private String text() {
        return heading.getText() + "\n" + table.rows().stream().map(line -> "\tat " + line + "\n").collect(Collectors.joining());
    }
}
