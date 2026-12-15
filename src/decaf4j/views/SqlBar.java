package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.controllers.DatabaseController.Kind;
import decaf4j.database.ConnectionProfile;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSeparator;
import javax.swing.SwingConstants;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;

/**
 * The bar over an SQL file's editor that makes it a console, as in IntelliJ IDEA: which connection and schema its
 * statements run on (remembered for the file), Execute (Ctrl+Enter: the statement at the caret, or the selected ones),
 * Explain Plan and Explain Analyze, Cancel, how many rows to fetch, auto-commit, Commit and Rollback while a
 * transaction is open, and the history. A production connection's bar is red, as DataGrip colours one.
 */
final class SqlBar extends JPanel {

    /**
     * What the bar's controls do, done by the database tool.
     */
    interface Actions {

        void execute(SqlBar bar, Kind kind);

        void cancel(SqlBar bar);

        /**
         * The user chose a connection or a schema.
         */
        void chose(SqlBar bar, String profileId, String schema);

        /**
         * The schema list is opened: the tool fills it with {@link #setSchemas}.
         */
        void listSchemas(SqlBar bar);

        void setAutoCommit(SqlBar bar, boolean on);

        void commit(SqlBar bar);

        void rollback(SqlBar bar);

        void history(SqlBar bar);

        void configure(SqlBar bar);
    }

    /**
     * A connection in the list; a null id is "no connection".
     */
    value record Choice(String id, String name, boolean production) {

        @Override
        public String toString() {
            return name;
        }
    }

    static final List<Integer> LIMITS = List.of(100, 500, 1000, 5000, 0);
    static final int DEFAULT_LIMIT = 500;
    private static final Choice NONE = new Choice(null, "<choose a connection>", false);
    private static final Color PRODUCTION = new Color(0xC94F4F);

    private final EditorTab tab;
    private final Actions actions;
    private final DefaultComboBoxModel<Choice> profileModel = new DefaultComboBoxModel<>();
    private final JComboBox<Choice> profile = new JComboBox<>(profileModel);
    private final DefaultComboBoxModel<String> schemaModel = new DefaultComboBoxModel<>();
    private final JComboBox<String> schema = new JComboBox<>(schemaModel);
    private final JComboBox<Integer> limit = new JComboBox<>(LIMITS.toArray(Integer[]::new));
    private final JButton execute;
    private final JButton explain;
    private final JButton analyze;
    private final JButton cancel;
    private final JCheckBox autoCommit = new JCheckBox("Auto-commit", true);
    private final JButton commit;
    private final JButton rollback;
    private final JLabel state = new JLabel();
    private boolean updating;

    SqlBar(EditorTab tab, Actions actions) {
        super(new BorderLayout());
        this.tab = tab;
        this.actions = actions;
        execute = button(
            "Execute",
            "Execute the statement at the caret, or the selected statements (Ctrl+Enter)",
            () -> actions.execute(this, Kind.EXECUTE)
        );
        explain = button(
            "Explain Plan",
            "Show how the server would run the statement, without running it",
            () -> actions.execute(this, Kind.EXPLAIN)
        );
        analyze = button(
            "Explain Analyze",
            "Run the statement and show its plan with what each step took; a statement that changes data is rolled back",
            () -> actions.execute(this, Kind.EXPLAIN_ANALYZE)
        );
        cancel = button(Icons.STOP, "Cancel the running statement", () -> actions.cancel(this));
        commit = button("Commit", "Commit the transaction", () -> actions.commit(this));
        rollback = button("Rollback", "Roll the transaction back", () -> actions.rollback(this));
        var history = button("History", "Statements run in this project (Ctrl+Alt+E)", () -> actions.history(this));
        var configure = button(Icons.SETTINGS, "Database connections", () -> actions.configure(this));
        execute.setIcon(Icons.RUN);
        execute.putClientProperty(FlatClientProperties.STYLE, "foreground: #3D9A50; font: bold");
        profile.setToolTipText("The connection this file's statements run on");
        profile.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                setIcon(Icons.DB_CONNECTION);
                if ((value instanceof Choice choice) && choice.production() && !selected) {
                    setForeground(PRODUCTION);
                }
                return this;
            }
        });
        schema.setEditable(true);
        schema.setToolTipText("The schema statements run in (in MySQL and MariaDB, the database); blank for the connection's");
        schema.setPrototypeDisplayValue("information_schema");
        limit.setToolTipText("How many rows to fetch at most");
        limit.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                setText(((value instanceof Integer rows) && (rows > 0)) ? rows + " rows" : "All rows");
                return this;
            }
        });
        limit.setSelectedItem(DEFAULT_LIMIT);
        profile.addActionListener(_ -> {
            if (!updating) {
                actions.chose(this, profileId(), "");
            }
        });
        schema.addActionListener(event -> {
            if (!updating && "comboBoxEdited".equals(event.getActionCommand())) {
                actions.chose(this, profileId(), schema());
            }
        });
        schema.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent event) {
                actions.listSchemas(SqlBar.this);
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
                if (!updating && (schema.getSelectedItem() != null)) {
                    actions.chose(SqlBar.this, profileId(), schema.getSelectedItem().toString().strip());
                }
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent event) {
                // Nothing chosen.
            }
        });
        autoCommit.setToolTipText("Commit each statement as it runs; off, changes wait for Commit or Rollback");
        autoCommit.addActionListener(_ -> {
            if (!updating) {
                actions.setAutoCommit(this, autoCommit.isSelected());
            }
        });
        var left = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        left.setOpaque(false);
        left.add(execute);
        left.add(explain);
        left.add(analyze);
        left.add(cancel);
        left.add(separator());
        left.add(limit);
        left.add(autoCommit);
        left.add(commit);
        left.add(rollback);
        left.add(separator());
        left.add(history);
        left.add(state);
        var right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        right.setOpaque(false);
        right.add(profile);
        right.add(schema);
        right.add(configure);
        add(left, BorderLayout.CENTER);
        add(right, BorderLayout.EAST);
        update(List.of(), null, "", false, true, false, false);
    }

    private static JSeparator separator() {
        var separator = new JSeparator(SwingConstants.VERTICAL);
        separator.setPreferredSize(new Dimension(2, 18));
        return separator;
    }

    private static JButton button(String text, String tip, Runnable action) {
        var button = new JButton(text);
        button.setToolTipText(tip);
        button.setFocusable(false);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        button.addActionListener(_ -> action.run());
        return button;
    }

    private static JButton button(Icon icon, String tip, Runnable action) {
        var button = button("", tip, action);
        button.setIcon(icon);
        return button;
    }

    EditorTab tab() {
        return tab;
    }

    /**
     * The connection chosen, or null.
     */
    String profileId() {
        return (profile.getSelectedItem() instanceof Choice choice) ? choice.id() : null;
    }

    String schema() {
        var item = schema.getEditor().getItem();
        return (item == null) ? "" : item.toString().strip();
    }

    /**
     * How many rows to fetch, 0 for all.
     */
    int limit() {
        return (limit.getSelectedItem() instanceof Integer rows) ? rows : DEFAULT_LIMIT;
    }

    /**
     * Shows the connections to choose from, the one chosen and its schema, and the chosen connection's state.
     */
    void update(List<ConnectionProfile> profiles,
                String profileId,
                String chosenSchema,
                boolean connected,
                boolean isAutoCommit,
                boolean pending,
                boolean running) {
        updating = true;
        try {
            profileModel.removeAllElements();
            profileModel.addElement(NONE);
            var selected = NONE;
            var production = false;
            for (var each : profiles) {
                var choice = new Choice(each.id(), each.displayName(), each.production());
                profileModel.addElement(choice);
                if (each.id().equals(profileId)) {
                    selected = choice;
                    production = each.production();
                }
            }
            profileModel.setSelectedItem(selected);
            if (!Objects.equals(schema(), chosenSchema)) {
                schema.getEditor().setItem(chosenSchema);
                schemaModel.setSelectedItem(chosenSchema);
            }
            var hasProfile = selected.id() != null;
            execute.setEnabled(hasProfile && !running);
            explain.setEnabled(hasProfile && !running);
            analyze.setEnabled(hasProfile && !running);
            cancel.setEnabled(running);
            schema.setEnabled(hasProfile);
            autoCommit.setSelected(isAutoCommit);
            autoCommit.setEnabled(hasProfile);
            commit.setEnabled(connected && !isAutoCommit);
            rollback.setEnabled(connected && !isAutoCommit);
            commit.setVisible(!isAutoCommit);
            rollback.setVisible(!isAutoCommit);
            var text = "";
            if (running) {
                text = "Running…";
            } else if (pending) {
                text = "Uncommitted changes";
            } else if (hasProfile && !connected) {
                text = "Not connected";
            }
            state.setText(text);
            state.setForeground(pending ? Theme.color(ColorScheme.Key.FILE_MODIFIED) : Theme.hint());
            setOpaque(production);
            setBackground(production ? PRODUCTION : null);
            if (production) {
                setBorder(BorderFactory.createMatteBorder(0, 0, 2, 0, PRODUCTION.darker()));
            } else {
                setBorder(BorderFactory.createEmptyBorder(0, 0, 1, 0));
            }
            setToolTipText(production ? "A production database: statements that change data are asked about first" : null);
        } finally {
            updating = false;
        }
        repaint();
    }

    /**
     * Fills the schema list, keeping what is typed.
     */
    void setSchemas(List<String> schemas) {
        updating = true;
        try {
            var typed = schema();
            schemaModel.removeAllElements();
            schemaModel.addElement("");
            for (var each : schemas) {
                schemaModel.addElement(each);
            }
            schema.getEditor().setItem(typed);
        } finally {
            updating = false;
        }
    }

    JComboBox<Choice> profileCombo() {
        return profile;
    }

    JComboBox<String> schemaCombo() {
        return schema;
    }

    JButton executeButton() {
        return execute;
    }

    JButton commitButton() {
        return commit;
    }

    JCheckBox autoCommitBox() {
        return autoCommit;
    }

    String stateText() {
        return state.getText();
    }
}
