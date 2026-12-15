package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Settings › Keymap: every action keys can be given to, with its keys, filtered by what is typed above the list. For
 * the action selected, its keys are listed below, each of which can be removed; a key is added by pressing it in the
 * field below the list and clicking Add. A key that another action has where this one works too is taken from that
 * one, and the status line says so. Reset gives an action its default keys back, Reset All every action; the defaults
 * are those of IntelliJ IDEA's keymap for the system, which the page names. Keys that differ from the defaults are
 * drawn in the colour of links.
 *
 * <p>Changes are kept in the page until the dialog applies them.
 */
final class KeymapPage extends JPanel {

    private final BiConsumer<String, Boolean> status;
    private Keymap keymap;
    private final List<IdeAction> shown = new ArrayList<>();
    private final ActionTable model = new ActionTable();
    private final JTable table = new JTable(model);
    private final JTextField filter = new JTextField();
    private final JLabel keysLabel = new JLabel(" ");
    private final DefaultListModel<KeyStroke> keysModel = new DefaultListModel<>();
    private final JList<KeyStroke> keysList = new JList<>(keysModel);
    private final JButton remove = new JButton("Remove");
    private final JTextField recorder = new JTextField(16);
    private final JButton add = new JButton("Add");
    private final JButton reset = new JButton("Reset");
    private KeyStroke recorded;

    /**
     * A page that edits {@code keymap}, saying what it did through {@code status} (a text, and whether it is a problem).
     */
    KeymapPage(Keymap keymap, BiConsumer<String, Boolean> status) {
        super(new BorderLayout());
        this.keymap = keymap;
        this.status = status;
        filter.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Filter by action, menu or key");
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
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(110);
        table.getColumnModel().getColumn(1).setPreferredWidth(260);
        table.getColumnModel().getColumn(2).setPreferredWidth(220);
        table.getColumnModel().getColumn(2).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable list,
                                                           Object value,
                                                           boolean selected,
                                                           boolean focused,
                                                           int row,
                                                           int column) {
                super.getTableCellRendererComponent(list, value, selected, focused, row, column);
                var action = shown.get(row);
                if (!selected && !keymap.keys(action).equals(Keymap.defaultKeys(action))) {
                    // Keys that differ from the defaults stand out.
                    setForeground(Theme.lookLink());
                } else if (!selected) {
                    setForeground(list.getForeground());
                }
                return this;
            }
        });
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showSelected();
            }
        });
        keysList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        keysList.setVisibleRowCount(3);
        keysList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof KeyStroke key) {
                    setText(Keymap.text(key));
                }
                return this;
            }
        });
        keysList.addListSelectionListener(_ -> remove.setEnabled(keysList.getSelectedValue() != null));
        recorder.setEditable(false);
        recorder.setFocusTraversalKeysEnabled(false);
        recorder.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Click here, then press the key");
        recorder.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent event) {
                event.consume();
                if (!Keymap.isModifier(event.getKeyCode())) {
                    record(KeyStroke.getKeyStroke(event.getKeyCode(), event.getModifiersEx()));
                }
            }

            @Override
            public void keyTyped(KeyEvent event) {
                event.consume();
            }

            @Override
            public void keyReleased(KeyEvent event) {
                event.consume();
            }
        });
        add.addActionListener(_ -> addRecorded());
        remove.addActionListener(_ -> {
            if (keysList.getSelectedValue() != null) {
                removeKey(keysList.getSelectedValue());
            }
        });
        reset.addActionListener(_ -> reset());
        var resetAll = new JButton("Reset All");
        resetAll.addActionListener(_ -> resetAll());
        layOut(resetAll);
        refilter();
        table.getSelectionModel().setSelectionInterval(0, 0);
    }

    /**
     * The keymap as edited.
     */
    Keymap keymap() {
        return keymap;
    }

    /**
     * The actions the filter lets through, in the list's order.
     */
    List<IdeAction> shown() {
        return List.copyOf(shown);
    }

    void filter(String text) {
        filter.setText(text);
    }

    void select(IdeAction action) {
        var row = shown.indexOf(action);
        if (row < 0) {
            filter.setText("");
            row = shown.indexOf(action);
        }
        table.getSelectionModel().setSelectionInterval(row, row);
        table.scrollRectToVisible(table.getCellRect(row, 0, true));
    }

    IdeAction selected() {
        var row = table.getSelectedRow();
        return (row < 0) ? null : shown.get(row);
    }

    /**
     * Takes a key to add, as pressing it in the field does.
     */
    void record(KeyStroke key) {
        recorded = key;
        recorder.setText(Keymap.text(key));
        add.setEnabled(selected() != null);
        var users = new ArrayList<String>();
        for (var action : IdeAction.values()) {
            if (keymap.keys(action).contains(key)) {
                users.add(name(action));
            }
        }
        if (users.isEmpty()) {
            status.accept(Keymap.text(key) + " is not the key of any action", false);
        } else {
            status.accept(Keymap.text(key) + " is the key of " + String.join(", ", users), false);
        }
    }

    JTextField recorder() {
        return recorder;
    }

    /**
     * Adds the key pressed to the selected action's keys, taking it from the actions that have it where this one works.
     */
    void addRecorded() {
        var action = selected();
        if ((action == null) || (recorded == null)) {
            status.accept("Select an action, and press a key in the field, to add it", true);
            return;
        }
        var key = recorded;
        if (keymap.keys(action).contains(key)) {
            status.accept(name(action) + " has " + Keymap.text(key) + " already", false);
            return;
        }
        var taken = new ArrayList<String>();
        for (var other : keymap.clashes(action, key)) {
            var rest = new ArrayList<KeyStroke>(keymap.keys(other));
            rest.remove(key);
            keymap = keymap.with(other, rest);
            taken.add(name(other));
        }
        var keys = new ArrayList<KeyStroke>(keymap.keys(action));
        keys.add(key);
        keymap = keymap.with(action, keys);
        changed(action);
        if (taken.isEmpty()) {
            status.accept(Keymap.text(key) + " is a key of " + name(action) + " now", false);
        } else {
            status.accept(Keymap.text(key) + " is a key of " + name(action) + " now, taken from " + String.join(", ", taken), false);
        }
    }

    /**
     * Takes a key away from the selected action.
     */
    void removeKey(KeyStroke key) {
        var action = selected();
        if (action == null) {
            return;
        }
        var keys = new ArrayList<KeyStroke>(keymap.keys(action));
        keys.remove(key);
        keymap = keymap.with(action, keys);
        changed(action);
        status.accept(name(action) + " no longer has " + Keymap.text(key), false);
    }

    /**
     * Gives the selected action its default keys back.
     */
    void reset() {
        var action = selected();
        if (action != null) {
            keymap = keymap.with(action, Keymap.defaultKeys(action));
            changed(action);
            status.accept(name(action) + " has its default keys", false);
        }
    }

    /**
     * Gives every action its default keys back.
     */
    void resetAll() {
        var action = selected();
        keymap = Keymap.defaults();
        changed(action);
        status.accept("Every action has its default keys", false);
    }

    private static String name(IdeAction action) {
        return action.group() + " › " + action.label();
    }

    private void changed(IdeAction action) {
        model.fireTableDataChanged();
        if (action != null) {
            var row = shown.indexOf(action);
            if (row >= 0) {
                table.getSelectionModel().setSelectionInterval(row, row);
            }
        }
        showSelected();
    }

    private void refilter() {
        var selected = selected();
        var words = filter.getText().strip().toLowerCase(Locale.ROOT);
        shown.clear();
        for (var action : IdeAction.values()) {
            var text = (action.group() + " " + action.label() + " " + Keymap.text(keymap.keys(action))).toLowerCase(Locale.ROOT);
            if (text.contains(words)) {
                shown.add(action);
            }
        }
        model.fireTableDataChanged();
        var row = shown.indexOf(selected);
        if (row >= 0) {
            table.getSelectionModel().setSelectionInterval(row, row);
        } else if (!shown.isEmpty()) {
            table.getSelectionModel().setSelectionInterval(0, 0);
        }
        showSelected();
    }

    private void showSelected() {
        var action = selected();
        keysModel.clear();
        if (action == null) {
            keysLabel.setText("Keys:");
            reset.setEnabled(false);
            add.setEnabled(false);
            remove.setEnabled(false);
            return;
        }
        keysLabel.setText("Keys of " + name(action) + ":");
        for (var key : keymap.keys(action)) {
            keysModel.addElement(key);
        }
        reset.setEnabled(!keymap.keys(action).equals(Keymap.defaultKeys(action)));
        add.setEnabled(recorded != null);
        remove.setEnabled(false);
    }

    private void layOut(JButton resetAll) {
        var top = new JPanel(new BorderLayout(6, 0));
        top.setBorder(BorderFactory.createEmptyBorder(4, 0, 6, 0));
        top.add(new JLabel("Find:"), BorderLayout.WEST);
        top.add(filter, BorderLayout.CENTER);
        var origin = new JLabel("Defaults: IntelliJ IDEA's " + DefaultKeymap.current().label() + " keymap");
        Theme.follow(origin, () -> origin.setForeground(Theme.hint()));
        top.add(origin, BorderLayout.EAST);

        var keys = new JPanel(new BorderLayout(6, 4));
        keys.setBorder(BorderFactory.createEmptyBorder(8, 0, 4, 0));
        keys.add(keysLabel, BorderLayout.NORTH);
        keys.add(new JScrollPane(keysList), BorderLayout.CENTER);
        var keyButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        keyButtons.add(remove);
        keyButtons.add(reset);
        keyButtons.add(resetAll);
        keys.add(keyButtons, BorderLayout.EAST);
        var adding = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        adding.add(new JLabel("New key:"));
        adding.add(recorder);
        adding.add(add);
        keys.add(adding, BorderLayout.SOUTH);

        setBorder(BorderFactory.createEmptyBorder(4, 8, 0, 8));
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(keys, BorderLayout.SOUTH);
    }

    /**
     * The list of actions: the menu or part of decaf4j, the action, and its keys.
     */
    private final class ActionTable extends AbstractTableModel {

        @Override
        public int getRowCount() {
            return shown.size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> "Menu";
                case 1 -> "Action";
                default -> "Keys";
            };
        }

        @Override
        public Object getValueAt(int row, int column) {
            var action = shown.get(row);
            return switch (column) {
                case 0 -> action.group();
                case 1 -> action.label();
                default -> Keymap.text(keymap.keys(action));
            };
        }
    }
}
