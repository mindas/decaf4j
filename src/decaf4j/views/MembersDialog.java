package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.analysis.Generate;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Asks which fields or inherited methods to write: a list to tick, narrowed by what is typed above it. Space or a click
 * ticks, the arrows move from the text field too, and Enter takes what is ticked, or, with nothing ticked, the one
 * highlighted, so that one method needs only its name typed.
 */
final class MembersDialog extends JDialog {

    private final List<Generate.Choice> choices;
    private final Set<String> ticked = new LinkedHashSet<>();
    private final JTextField filter = new JTextField();
    private final DefaultListModel<Generate.Choice> model = new DefaultListModel<>();
    private final JList<Generate.Choice> list = new JList<>(model);
    private final boolean mayBeNone;
    private List<String> answer;

    MembersDialog(Component owner, Generate.Proposal proposal) {
        super(SwingUtilities.getWindowAncestor(owner), title(proposal), ModalityType.APPLICATION_MODAL);
        choices = proposal.choices();
        mayBeNone = (proposal.kind() == Generate.Kind.CONSTRUCTOR) || (proposal.kind() == Generate.Kind.TO_STRING);
        choices.stream().filter(Generate.Choice::suggested).map(Generate.Choice::id).forEach(ticked::add);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(16);
        list.setCellRenderer(renderer());
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                var row = list.locationToIndex(event.getPoint());
                if ((row >= 0) && list.getCellBounds(row, row).contains(event.getPoint())) {
                    toggle(model.get(row));
                }
            }
        });
        bind(list, "SPACE", this::toggleHighlighted);
        var hint = proposal.kind().ofMethods() ? "Type a method's name" : "Type a field's name";
        filter.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, hint);
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                fill();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                fill();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                fill();
            }
        });
        bind(filter, "DOWN", () -> move(1));
        bind(filter, "UP", () -> move(-1));
        bind(filter, "ctrl SPACE", this::toggleHighlighted);

        var all = new JButton("Select All");
        var none = new JButton("Select None");
        all.addActionListener(_ -> {
            shown().forEach(choice -> ticked.add(choice.id()));
            list.repaint();
        });
        none.addActionListener(_ -> {
            shown().forEach(choice -> ticked.remove(choice.id()));
            list.repaint();
        });
        var ok = new JButton("OK");
        var cancel = new JButton("Cancel");
        ok.addActionListener(_ -> accept());
        cancel.addActionListener(_ -> dispose());
        var left = new JPanel(new FlowLayout(FlowLayout.LEFT));
        left.add(all);
        left.add(none);
        var right = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        right.add(ok);
        right.add(cancel);
        var bottom = new JPanel(new BorderLayout());
        bottom.add(left, BorderLayout.WEST);
        bottom.add(right, BorderLayout.EAST);

        var scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(560, 340));
        var body = new JPanel(new BorderLayout(0, 6));
        body.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));
        body.add(filter, BorderLayout.NORTH);
        body.add(scroll, BorderLayout.CENTER);
        add(body, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        fill();
        pack();
        setLocationRelativeTo(owner);
    }

    private static String title(Generate.Proposal proposal) {
        var what = switch (proposal.kind()) {
            case CONSTRUCTOR -> "Fields the Constructor Sets";
            case OVERRIDE -> "Methods to Override";
            case IMPLEMENT -> "Methods to Implement";
            default -> "Fields for " + proposal.kind().label();
        };
        return what + " in " + proposal.className();
    }

    /**
     * Asks, and returns the ids of what was chosen, in the order listed; null when the user gave up.
     */
    List<String> ask() {
        setVisible(true);
        return answer;
    }

    JTextField filter() {
        return filter;
    }

    /**
     * What is listed now.
     */
    List<Generate.Choice> shown() {
        return List.copyOf(Collections.list(model.elements()));
    }

    void accept() {
        if (ticked.isEmpty() && !mayBeNone) {
            var highlighted = list.getSelectedValue();
            if (highlighted == null) {
                return;
            }
            ticked.add(highlighted.id());
        }
        answer = choices.stream().map(Generate.Choice::id).filter(ticked::contains).toList();
        dispose();
    }

    private ListCellRenderer<Generate.Choice> renderer() {
        var row = new JPanel(new BorderLayout(12, 0));
        var box = new JCheckBox();
        var from = new JLabel();
        box.setOpaque(false);
        row.setBorder(BorderFactory.createEmptyBorder(1, 4, 1, 8));
        row.add(box, BorderLayout.CENTER);
        row.add(from, BorderLayout.EAST);
        return (_, choice, _, selected, _) -> {
            box.setText(choice.label());
            box.setSelected(ticked.contains(choice.id()));
            from.setText(choice.from().substring(choice.from().lastIndexOf('.') + 1));
            row.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            box.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            from.setForeground(selected ? list.getSelectionForeground() : Theme.hint());
            return row;
        };
    }

    /**
     * Lists what has the text typed in it: names that start with it first.
     */
    private void fill() {
        var typed = filter.getText().strip().toLowerCase(Locale.ROOT);
        model.clear();
        for (var starting : List.of(true, false)) {
            for (var choice : choices) {
                var label = choice.label().toLowerCase(Locale.ROOT);
                if (label.contains(typed) && (label.startsWith(typed) == starting)) {
                    model.addElement(choice);
                }
            }
        }
        if (!model.isEmpty()) {
            list.setSelectedIndex(0);
            list.ensureIndexIsVisible(0);
        }
    }

    private void move(int by) {
        if (model.isEmpty()) {
            return;
        }
        var row = Math.clamp(list.getSelectedIndex() + by, 0, model.size() - 1);
        list.setSelectedIndex(row);
        list.ensureIndexIsVisible(row);
    }

    private void toggleHighlighted() {
        var highlighted = list.getSelectedValue();
        if (highlighted != null) {
            toggle(highlighted);
        }
    }

    private void toggle(Generate.Choice choice) {
        if (!ticked.remove(choice.id())) {
            ticked.add(choice.id());
        }
        list.repaint();
    }

    private static void bind(JComponent component, String key, Runnable run) {
        component.getInputMap().put(KeyStroke.getKeyStroke(key), key);
        component.getActionMap().put(key, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                run.run();
            }
        });
    }
}
