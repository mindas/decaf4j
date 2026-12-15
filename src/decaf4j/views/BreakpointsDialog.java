package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.debug.Breakpoint;
import decaf4j.debug.Breakpoints;
import decaf4j.debug.ExceptionBreakpoint;
import decaf4j.debug.Expression;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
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
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Run › View Breakpoints: the project's line breakpoints and exception breakpoints in a list, and for the one selected
 * its condition (a Java expression; it stops only where that is true) and, for an exception breakpoint, whether it stops
 * where the exception is caught, where it is not, or both. Exception breakpoints are added by class name and removed
 * here; line breakpoints are added in the editor's gutter. Changes are kept only on OK.
 */
final class BreakpointsDialog extends JDialog {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * A row of the list.
     */
    private sealed interface Entry {
    }

    private value record LineEntry(Breakpoint breakpoint) implements Entry {
    }

    private value record ExceptionEntry(ExceptionBreakpoint breakpoint) implements Entry {
    }

    private final Path root;
    private final DefaultListModel<Entry> model = new DefaultListModel<>();
    private final JList<Entry> list = new JList<>(model);
    private final JTextField condition = new JTextField();
    private final JCheckBox caught = new JCheckBox("Where the program catches it");
    private final JCheckBox uncaught = new JCheckBox("Where nothing catches it");
    private final JTextField exceptionClass = new JTextField();
    private final JButton remove = new JButton("Remove");
    private final JLabel problem = new JLabel(" ");
    private final JLabel what = new JLabel(" ");
    private boolean showing;
    private Breakpoints result;

    /**
     * A dialog for a project's breakpoints, selecting {@code selected} (a line breakpoint or an exception breakpoint of
     * them) when it is not null; {@code root} is the project folder, null when there is none.
     */
    BreakpointsDialog(Window owner, Path root, Breakpoints breakpoints, Object selected) {
        super(owner, "Breakpoints", ModalityType.APPLICATION_MODAL);
        this.root = root;
        for (var each : breakpoints.sorted()) {
            model.addElement(new LineEntry(each));
        }
        for (var each : breakpoints.exceptions()) {
            model.addElement(new ExceptionEntry(each));
        }
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new EntryRenderer());
        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showSelected();
            }
        });
        condition.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                edited();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                edited();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                edited();
            }
        });
        caught.addActionListener(_ -> edited());
        uncaught.addActionListener(_ -> edited());
        Theme.followEditorFont(condition);
        condition.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Stop only when this is true, such as n > 3 && name.equals(\"bob\")");
        exceptionClass.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "java.lang.IllegalStateException, or java.lang.Throwable for any");
        exceptionClass.addActionListener(_ -> addException());
        remove.addActionListener(_ -> removeSelected());
        Theme.follow(problem, () -> problem.setForeground(Theme.problem()));
        layOut();
        for (var i = 0; i < model.size(); i++) {
            var matches = switch (model.get(i)) {
                case LineEntry(var breakpoint) -> breakpoint.equals(selected);
                case ExceptionEntry(var breakpoint) -> breakpoint.equals(selected);
            };
            if (matches) {
                list.setSelectedIndex(i);
            }
        }
        if ((list.getSelectedIndex() < 0) && !model.isEmpty()) {
            list.setSelectedIndex(0);
        }
        showSelected();
        setSize(860, 480);
        setLocationRelativeTo(owner);
    }

    /**
     * Shows the dialog and waits for the user: the breakpoints as edited, or null when they cancelled.
     */
    Breakpoints ask() {
        setVisible(true);
        return result;
    }

    private void layOut() {
        var left = new JPanel(new BorderLayout());
        left.add(new JScrollPane(list), BorderLayout.CENTER);
        var adding = new JPanel(new BorderLayout(4, 0));
        adding.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        var add = new JButton("Add Exception Breakpoint");
        add.addActionListener(_ -> addException());
        adding.add(exceptionClass, BorderLayout.CENTER);
        adding.add(add, BorderLayout.EAST);
        left.add(adding, BorderLayout.SOUTH);
        left.setPreferredSize(new Dimension(420, 0));
        left.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 0));

        var form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        var row = 0;
        row = line(form, row, what);
        row = line(form, row, new JLabel("Condition:"));
        row = line(form, row, condition);
        row = line(form, row, new JLabel("Stop at the exception:"));
        row = line(form, row, caught);
        row = line(form, row, uncaught);
        row = line(form, row, remove);
        var help = new JLabel("""
            <html><body style="width: 260px">A condition is a Java expression, worked out where the breakpoint is \
            reached: the program stops only when it is true. One that cannot be worked out stops the program and says \
            why.<br><br>An exception breakpoint stops where an exception of the class, or of a subclass, is thrown. \
            Line breakpoints are added by clicking a line's number.</html>""");
        Theme.follow(help, () -> help.setForeground(Theme.hint()));
        var constraints = new GridBagConstraints();
        constraints.gridy = row;
        constraints.weightx = 1;
        constraints.weighty = 1;
        constraints.anchor = GridBagConstraints.NORTHWEST;
        constraints.insets = new Insets(12, 0, 0, 0);
        form.add(help, constraints);

        var ok = new JButton("OK");
        ok.addActionListener(_ -> finish());
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        var bottom = new JPanel(new BorderLayout());
        problem.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 0));
        bottom.add(problem, BorderLayout.CENTER);
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(ok);
        buttons.add(cancel);
        bottom.add(buttons, BorderLayout.EAST);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);

        add(left, BorderLayout.WEST);
        add(form, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
    }

    private static int line(JPanel form, int row, JComponent component) {
        var constraints = new GridBagConstraints();
        constraints.gridy = row;
        constraints.weightx = 1;
        constraints.fill = (component instanceof JTextField) ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
        constraints.anchor = GridBagConstraints.WEST;
        constraints.insets = new Insets(3, 0, 3, 0);
        form.add(component, constraints);
        return row + 1;
    }

    /**
     * Fills the form from the breakpoint selected; a line breakpoint has no exception settings.
     */
    private void showSelected() {
        showing = true;
        try {
            var entry = list.getSelectedValue();
            var isException = entry instanceof ExceptionEntry;
            switch (entry) {
                case LineEntry(var breakpoint) -> {
                    what.setText("Line " + breakpoint.line() + " of " + shown(breakpoint.file()));
                    condition.setText(breakpoint.condition());
                    caught.setSelected(false);
                    uncaught.setSelected(false);
                }
                case ExceptionEntry(var breakpoint) -> {
                    what.setText("Exceptions of " + breakpoint.className());
                    condition.setText(breakpoint.condition());
                    caught.setSelected(breakpoint.caught());
                    uncaught.setSelected(breakpoint.uncaught());
                }
                case null -> {
                    what.setText("No breakpoints: click a line's number in the editor, or add an exception breakpoint");
                    condition.setText("");
                    caught.setSelected(false);
                    uncaught.setSelected(false);
                }
            }
            condition.setEnabled(entry != null);
            remove.setEnabled(entry != null);
            caught.setEnabled(isException);
            uncaught.setEnabled(isException);
        } finally {
            showing = false;
        }
    }

    /**
     * Puts what the form shows into the breakpoint selected.
     */
    private void edited() {
        var index = list.getSelectedIndex();
        if (showing || (index < 0)) {
            return;
        }
        var text = condition.getText();
        var changed = switch (model.get(index)) {
            case LineEntry(var breakpoint) -> new LineEntry(new Breakpoint(breakpoint.file(), breakpoint.line(), text));
            case ExceptionEntry(var breakpoint) -> {
                yield new ExceptionEntry(new ExceptionBreakpoint(breakpoint.className(), caught.isSelected(), uncaught.isSelected(), text));
            }
        };
        if (!changed.equals(model.get(index))) {
            model.set(index, changed);
        }
        problem.setText(" ");
    }

    /**
     * Adds an exception breakpoint on the class named in the field below the list, or selects the one there is.
     */
    void addException() {
        var name = exceptionClass.getText().strip();
        if (!ExceptionBreakpoint.isClassName(name)) {
            problem.setText(name.isEmpty() ? "Name an exception class to stop at." : name + " is not a class name.");
            return;
        }
        for (var i = 0; i < model.size(); i++) {
            if ((model.get(i) instanceof ExceptionEntry(var breakpoint)) && breakpoint.className().equals(name)) {
                list.setSelectedIndex(i);
                exceptionClass.setText("");
                return;
            }
        }
        model.addElement(new ExceptionEntry(ExceptionBreakpoint.of(name)));
        list.setSelectedIndex(model.size() - 1);
        exceptionClass.setText("");
        problem.setText(" ");
    }

    void removeSelected() {
        var index = list.getSelectedIndex();
        if (index < 0) {
            return;
        }
        model.remove(index);
        if (!model.isEmpty()) {
            list.setSelectedIndex(Math.min(index, model.size() - 1));
        }
        showSelected();
    }

    /**
     * Closes the dialog with the breakpoints as edited, unless a condition is not an expression the debugger takes;
     * returns whether it closed.
     */
    boolean finish() {
        var lines = new LinkedHashSet<Breakpoint>();
        var exceptions = new ArrayList<ExceptionBreakpoint>();
        for (var i = 0; i < model.size(); i++) {
            var entry = model.get(i);
            var text = switch (entry) {
                case LineEntry(var breakpoint) -> breakpoint.condition();
                case ExceptionEntry(var breakpoint) -> breakpoint.condition();
            };
            if (!text.isEmpty()) {
                try {
                    Expression.parse(text);
                } catch (IllegalArgumentException e) {
                    list.setSelectedIndex(i);
                    problem.setText("The condition is not an expression the debugger takes: " + e.getMessage());
                    return false;
                }
            }
            switch (entry) {
                case LineEntry(var breakpoint) -> lines.add(breakpoint);
                case ExceptionEntry(var breakpoint) -> exceptions.add(breakpoint);
            }
        }
        result = new Breakpoints(lines, exceptions);
        dispose();
        return true;
    }

    /**
     * The breakpoints the dialog closed with, for tests; null until OK.
     */
    Breakpoints result() {
        return result;
    }

    /**
     * The list's rows as shown, for tests.
     */
    List<String> rows() {
        var rows = new ArrayList<String>();
        for (var i = 0; i < model.size(); i++) {
            rows.add(label(model.get(i)));
        }
        return rows;
    }

    JList<?> breakpointList() {
        return list;
    }

    JTextField conditionField() {
        return condition;
    }

    JCheckBox caughtBox() {
        return caught;
    }

    JCheckBox uncaughtBox() {
        return uncaught;
    }

    JTextField exceptionField() {
        return exceptionClass;
    }

    String problem() {
        return problem.getText().isBlank() ? null : problem.getText();
    }

    private String shown(Path file) {
        if ((root != null) && file.startsWith(root.toAbsolutePath().normalize())) {
            return root.toAbsolutePath().normalize().relativize(file).toString().replace('\\', '/');
        }
        return file.toString();
    }

    /**
     * A row as plain text: {@code Calc.java:12 when n > 3}, {@code IllegalStateException (caught and uncaught)}.
     */
    private static String label(Entry entry) {
        return switch (entry) {
            case LineEntry(var breakpoint) -> {
                var where = breakpoint.file().getFileName() + ":" + breakpoint.line();
                yield breakpoint.isConditional() ? where + " when " + breakpoint.condition() : where;
            }
            case ExceptionEntry(var breakpoint) -> {
                var what = breakpoint.className() + " (" + breakpoint.when() + ")";
                yield breakpoint.isConditional() ? what + " when " + breakpoint.condition() : what;
            }
        };
    }

    /**
     * A row with a red dot for a line breakpoint and a lightning bolt for an exception breakpoint, and the condition
     * in grey.
     */
    private final class EntryRenderer extends DefaultListCellRenderer {

        @Override
        public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
            super.getListCellRendererComponent(owner, value, index, selected, focused);
            if (!(value instanceof Entry entry)) {
                return this;
            }
            var html = new StringBuilder("<html>");
            String condition;
            switch (entry) {
                case LineEntry(var breakpoint) -> {
                    html.append(colored("● ", Theme.color(Key.BREAKPOINT)));
                    html.append(HTML.escape(breakpoint.file().getFileName() + ":" + breakpoint.line()));
                    condition = breakpoint.condition();
                    setToolTipText(shown(breakpoint.file()));
                }
                case ExceptionEntry(var breakpoint) -> {
                    html.append(colored("⚡ ", Theme.color(Key.BREAKPOINT))).append(HTML.escape(breakpoint.className()));
                    html.append(colored(" " + breakpoint.when(), Theme.hint()));
                    condition = breakpoint.condition();
                    setToolTipText(null);
                }
            }
            if (!condition.isEmpty()) {
                html.append(colored(" when " + condition, Theme.hint()));
            }
            setText(html.append("</html>").toString());
            return this;
        }

        private static String colored(String text, Color color) {
            return "<font color='" + String.format("#%06X", color.getRGB() & 0xFFFFFF) + "'>" + HTML.escape(text) + "</font>";
        }
    }
}
