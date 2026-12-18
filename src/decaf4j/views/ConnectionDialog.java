package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.controllers.DatabaseController;
import decaf4j.database.ConnectionProfile;
import decaf4j.database.ConnectionProfiles;
import decaf4j.database.DatabaseKind;
import decaf4j.database.Drivers;
import decaf4j.database.PasswordStorage;
import decaf4j.database.Passwords;
import decaf4j.database.SslMode;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;

/**
 * The project's connection profiles, as IntelliJ IDEA's Data Sources dialog shows them: a list of them on the left, with
 * buttons to add one for a kind of database, copy one or remove one, and the chosen one's settings on the right. The
 * General tab has the server's address, the user, the password and what is done with it (asked for each time, kept
 * until decaf4j closes, saved in the user's config folder, or none), the URL when the address is not enough, the driver,
 * and Test Connection; Options has SSL, the schema to start in, SQL to run on connecting, read-only and production
 * marks, and the time limit a statement has; Driver Properties has whatever else the driver takes.
 */
final class ConnectionDialog extends JDialog {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * What the dialog was closed with: the profiles as edited, and the one chosen when it closed (null for none).
     */
    value record Result(ConnectionProfiles profiles, String chosenId) {
    }

    private final DatabaseController controller;
    private final DefaultListModel<ConnectionProfile> profiles = new DefaultListModel<>();
    private final JList<ConnectionProfile> list = new JList<>(profiles);
    private final Map<String, String> typedPasswords = new HashMap<>();
    private final Set<String> removed = new HashSet<>();
    private ConnectionProfiles original;
    private Result result;
    private int shown = -1;
    private boolean loading;

    private final JTextField name = new JTextField(24);
    private final JComboBox<DatabaseKind> kind = new JComboBox<>(DatabaseKind.choices().toArray(DatabaseKind[]::new));
    private final JTextField host = new JTextField(18);
    private final JSpinner port = new JSpinner(new SpinnerNumberModel(5432, 0, 65535, 1));
    private final JTextField database = new JTextField(18);
    private final JTextField user = new JTextField(18);
    private final JPasswordField password = new JPasswordField(18);
    private final JComboBox<PasswordStorage> storage = new JComboBox<>(PasswordStorage.values());
    private final JTextField url = new JTextField(30);
    private final JLabel driver = new JLabel();
    private final JLabel testResult = new JLabel(" ");
    private final JButton test = new JButton("Test Connection");
    private final JComboBox<SslMode> ssl = new JComboBox<>(SslMode.values());
    private final JTextField schema = new JTextField(18);
    private final JTextField driverClass = new JTextField(24);
    private final JTextArea initSql = new JTextArea(4, 30);
    private final JCheckBox readOnly = new JCheckBox("Read-only: refuse statements that change data");
    private final JCheckBox production = new JCheckBox("Production: a red bar over its consoles, and asks before changing data");
    private final JSpinner timeLimit = new JSpinner(new SpinnerNumberModel(ConnectionProfile.DEFAULT_TIME_LIMIT, 0, Integer.MAX_VALUE, 30));
    private final DefaultTableModel properties = new DefaultTableModel(new Object[] {"Property", "Value"}, 0);
    private final JPanel form = new JPanel(new BorderLayout());
    private final JLabel empty = new JLabel("Add a connection with + to start.", JLabel.CENTER);

    ConnectionDialog(Component owner, DatabaseController controller, ConnectionProfiles current, String chosenId) {
        super(SwingUtilities.getWindowAncestor(owner), "Database Connections", ModalityType.APPLICATION_MODAL);
        this.controller = controller;
        original = current;
        for (var profile : current.profiles()) {
            profiles.addElement(profile);
        }
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(owner, value, index, selected, focused);
                if (value instanceof ConnectionProfile profile) {
                    var shownName = profile.displayName();
                    setText("<html>" + HTML.escape(shownName) + "<br><small>" + profile.kind().label()
                        + (profile.production() ? " · production" : "") + "</small></html>");
                    if (profile.production() && !selected) {
                        setForeground(Theme.problem());
                    }
                }
                setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
                return this;
            }
        });
        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showProfile(list.getSelectedIndex());
            }
        });

        var left = new JPanel(new BorderLayout());
        var listBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        var add = small(Icons.ADD, "Add a connection");
        add.addActionListener(_ -> addMenu(add));
        var remove = small(Icons.REMOVE, "Remove the connection");
        remove.addActionListener(_ -> removeSelected());
        var copy = small(Icons.COPY, "Copy the connection");
        copy.addActionListener(_ -> copySelected());
        listBar.add(add);
        listBar.add(remove);
        listBar.add(copy);
        left.add(listBar, BorderLayout.NORTH);
        left.add(new JScrollPane(list), BorderLayout.CENTER);
        left.setPreferredSize(new Dimension(220, 420));

        var tabs = new JTabbedPane();
        tabs.addTab("General", general());
        tabs.addTab("Options", options());
        tabs.addTab("Driver Properties", propertiesPanel());
        form.add(tabs, BorderLayout.CENTER);

        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, form);
        split.setBorder(BorderFactory.createEmptyBorder());
        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var ok = new JButton("OK");
        var cancel = new JButton("Cancel");
        ok.addActionListener(_ -> accept());
        cancel.addActionListener(_ -> dispose());
        bottom.add(ok);
        bottom.add(cancel);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        add(split, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);

        listen();
        var index = 0;
        for (var i = 0; i < profiles.size(); i++) {
            if (profiles.get(i).id().equals(chosenId)) {
                index = i;
            }
        }
        if (profiles.isEmpty()) {
            showProfile(-1);
        } else {
            list.setSelectedIndex(index);
        }
        pack();
        setMinimumSize(new Dimension(760, 500));
        setLocationRelativeTo(owner);
    }

    /**
     * Shows the dialog and gives what it was closed with, or null when it was cancelled.
     */
    static Result edit(Component owner, DatabaseController controller, ConnectionProfiles current, String chosenId) {
        var dialog = new ConnectionDialog(owner, controller, current, chosenId);
        dialog.setVisible(true);
        return dialog.result;
    }

    /**
     * Opens the dialog with a new profile for a kind of database already added.
     */
    static Result create(Component owner, DatabaseController controller, ConnectionProfiles current, DatabaseKind kind) {
        var dialog = new ConnectionDialog(owner, controller, current, null);
        dialog.addProfile(kind);
        dialog.setVisible(true);
        return dialog.result;
    }

    private JPanel general() {
        var panel = new FormPanel();
        panel.row("Name:", name);
        panel.row("Database:", kind);
        var address = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        address.add(host);
        address.add(new JLabel("  Port: "));
        address.add(port);
        panel.row("Host:", address);
        panel.row("Database name:", database);
        panel.row("User:", user);
        var secret = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        secret.add(password);
        secret.add(new JLabel("  "));
        secret.add(storage);
        panel.row("Password:", secret);
        panel.row("URL:", url);
        url.setToolTipText("Leave blank to build the URL from the host, port and database; a URL given here is used as it is");
        var driverRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        driverRow.add(driver);
        driverRow.add(new JLabel("  "));
        var chooseDriver = new JButton("Driver Files…");
        chooseDriver.addActionListener(_ -> chooseDriver());
        driverRow.add(chooseDriver);
        panel.row("Driver:", driverRow);
        var testRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        test.addActionListener(_ -> testConnection());
        testRow.add(test);
        panel.row("", testRow);
        panel.row("", testResult);
        return panel.done();
    }

    private JPanel options() {
        var panel = new FormPanel();
        panel.row("SSL:", ssl);
        panel.row("Schema:", schema);
        schema.setToolTipText("The schema (in MySQL and MariaDB, the database) to start in; blank for the user's default");
        panel.row("Driver class:", driverClass);
        panel.row("", readOnly);
        panel.row("", production);
        var limitRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        limitRow.add(timeLimit);
        limitRow.add(new JLabel("  seconds, 0 for none"));
        timeLimit.setToolTipText(
            "<html>The server stops a statement that runs longer, even when decaf4j is no longer there to cancel it<br>"
                + "(on MySQL, SELECTs only). Exports are under it too.</html>"
        );
        panel.row("Time limit:", limitRow);
        initSql.setLineWrap(true);
        Theme.followEditorFont(initSql);
        panel.row("Run on connecting:", new JScrollPane(initSql));
        return panel.done();
    }

    private JPanel propertiesPanel() {
        var panel = new JPanel(new BorderLayout());
        var table = new JTable(properties);
        table.putClientProperty("terminateEditOnFocusLost", true);
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        var add = small(Icons.ADD, "Add a property");
        add.addActionListener(_ -> {
            properties.addRow(new Object[] {"", ""});
            var row = properties.getRowCount() - 1;
            table.editCellAt(row, 0);
            table.changeSelection(row, 0, false, false);
        });
        var remove = small(Icons.REMOVE, "Remove the property");
        remove.addActionListener(_ -> {
            if (table.isEditing()) {
                table.getCellEditor().stopCellEditing();
            }
            var rows = table.getSelectedRows();
            for (var i = rows.length - 1; i >= 0; i--) {
                properties.removeRow(rows[i]);
            }
        });
        bar.add(add);
        bar.add(remove);
        panel.add(bar, BorderLayout.NORTH);
        var note = new JLabel("Passed to the driver as they are, over the ones decaf4j sets (SSL, timeouts, the application name).");
        note.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        panel.add(note, BorderLayout.SOUTH);
        return panel;
    }

    private static JButton small(Icon icon, String tip) {
        var button = new JButton(icon);
        button.setToolTipText(tip);
        button.setFocusable(false);
        return button;
    }

    private void listen() {
        var changed = new DocumentListener() {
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
        };
        for (var field : List.of(name, host, database, user, url)) {
            field.getDocument().addDocumentListener(changed);
        }
        password.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                typed();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                typed();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                typed();
            }
        });
        port.addChangeListener(_ -> edited());
        kind.addActionListener(_ -> kindChanged());
        storage.addActionListener(_ -> {
            password.setEnabled(storage.getSelectedItem() != PasswordStorage.NONE);
            edited();
        });
    }

    private void typed() {
        if (!loading && (shown >= 0)) {
            typedPasswords.put(profiles.get(shown).id(), new String(password.getPassword()));
        }
    }

    /**
     * Keeps what the form shows in the list as it is typed, so the list's names follow.
     */
    private void edited() {
        if (loading || (shown < 0)) {
            return;
        }
        var profile = read(profiles.get(shown));
        profiles.set(shown, profile);
        url.putClientProperty("JTextField.placeholderText", profile.kind().url(profile.host(), profile.port(), profile.database()));
        url.repaint();
    }

    private void kindChanged() {
        if (loading || (shown < 0)) {
            return;
        }
        var before = profiles.get(shown).kind();
        var after = (DatabaseKind) kind.getSelectedItem();
        loading = true;
        try {
            if ((int) port.getValue() == before.defaultPort()) {
                port.setValue(after.defaultPort());
            }
            if (user.getText().equals(before.defaultUser())) {
                user.setText(after.defaultUser());
            }
            driverClass.putClientProperty("JTextField.placeholderText", after.driverClass());
        } finally {
            loading = false;
        }
        edited();
        showDriver();
    }

    private void showProfile(int index) {
        if ((shown >= 0) && (shown < profiles.size()) && (shown != index)) {
            profiles.set(shown, read(profiles.get(shown)));
        }
        shown = index;
        form.setVisible(index >= 0);
        if (index < 0) {
            return;
        }
        var profile = profiles.get(index);
        loading = true;
        try {
            name.setText(profile.name());
            name.putClientProperty("JTextField.placeholderText", profile.displayName());
            kind.setSelectedItem(profile.kind());
            host.setText(profile.host());
            port.setValue(profile.port());
            database.setText(profile.database());
            user.setText(profile.user());
            password.setText(typedPasswords.getOrDefault(profile.id(), ""));
            var saved = Passwords.isSaved(profile.id()) ? "saved" : "";
            password.putClientProperty("JTextField.placeholderText", typedPasswords.containsKey(profile.id()) ? "" : saved);
            storage.setSelectedItem(profile.passwordStorage());
            password.setEnabled(profile.passwordStorage() != PasswordStorage.NONE);
            url.setText(profile.url());
            url.putClientProperty("JTextField.placeholderText", profile.kind().url(profile.host(), profile.port(), profile.database()));
            ssl.setSelectedItem(profile.ssl());
            schema.setText(profile.schema());
            driverClass.setText(profile.driverClass());
            driverClass.putClientProperty("JTextField.placeholderText", profile.kind().driverClass());
            initSql.setText(profile.initSql());
            readOnly.setSelected(profile.readOnly());
            production.setSelected(profile.production());
            timeLimit.setValue(profile.timeLimit());
            properties.setRowCount(0);
            for (var entry : profile.properties().entrySet()) {
                properties.addRow(new Object[] {entry.getKey(), entry.getValue()});
            }
            testResult.setText(" ");
        } finally {
            loading = false;
        }
        showDriver();
    }

    /**
     * The profile the form shows, keeping {@code base}'s id.
     */
    private ConnectionProfile read(ConnectionProfile base) {
        var given = new LinkedHashMap<String, String>();
        for (var row = 0; row < properties.getRowCount(); row++) {
            var key = String.valueOf(properties.getValueAt(row, 0)).strip();
            var value = String.valueOf(properties.getValueAt(row, 1));
            if (!key.isEmpty()) {
                given.put(key, value);
            }
        }
        return new ConnectionProfile(
            base.id(),
            name.getText().strip(),
            (DatabaseKind) kind.getSelectedItem(),
            host.getText().strip(),
            (int) port.getValue(),
            database.getText().strip(),
            user.getText().strip(),
            (PasswordStorage) storage.getSelectedItem(),
            (SslMode) ssl.getSelectedItem(),
            url.getText().strip(),
            driverClass.getText().strip(),
            given,
            initSql.getText(),
            schema.getText().strip(),
            readOnly.isSelected(),
            production.isSelected(),
            (int) timeLimit.getValue()
        );
    }

    private void showDriver() {
        if (shown < 0) {
            return;
        }
        var jars = Drivers.jars(read(profiles.get(shown)));
        if (jars.isEmpty()) {
            driver.setText("None chosen yet: decaf4j does not come with drivers");
            driver.setForeground(Theme.problem());
        } else {
            var names = jars.stream().map(jar -> jar.getFileName().toString()).toList();
            driver.setText(String.join(", ", names));
            driver.setForeground(getForeground());
            driver.setToolTipText(String.join("\n", jars.stream().map(Object::toString).toList()));
        }
    }

    private void chooseDriver() {
        var profile = read(profiles.get(shown));
        var jars = DriverDialog.choose(this, profile, null);
        if (jars == null) {
            return;
        }
        try {
            Drivers.choose(profile, jars);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "The driver could not be kept: " + e.getMessage(), "Driver", JOptionPane.ERROR_MESSAGE);
        }
        showDriver();
    }

    private void testConnection() {
        var profile = read(profiles.get(shown));
        var typed = typedPasswords.get(profile.id());
        var secret = (typed != null) ? typed : Passwords.find(profile);
        if ((secret == null) && (profile.passwordStorage() != PasswordStorage.NONE)) {
            secret = PasswordPrompt.ask(this, profile, null);
            if (secret == null) {
                return;
            }
        }
        test.setEnabled(false);
        testResult.setForeground(getForeground());
        testResult.setText("Connecting…");
        controller.test(profile, secret, tested -> SwingUtilities.invokeLater(() -> {
            test.setEnabled(true);
            testResult.setForeground(tested.connected() ? getForeground() : Theme.problem());
            var mark = tested.connected() ? "✓ " : "✗ ";
            testResult.setText("<html><body style='width:380px'>" + HTML.escape(mark + tested.message()) + "</body></html>");
            showDriver();
        }));
    }

    private void addMenu(JComponent invoker) {
        var menu = new JPopupMenu();
        for (var each : DatabaseKind.choices()) {
            var item = new JMenuItem(each.label());
            item.addActionListener(_ -> addProfile(each));
            menu.add(item);
        }
        menu.show(invoker, 0, invoker.getHeight());
    }

    void addProfile(DatabaseKind newKind) {
        var fresh = ConnectionProfile.fresh(newKind);
        var names = new ConnectionProfiles(profileList(), Map.of());
        fresh = fresh.withName(names.freeName(newKind.label()));
        profiles.addElement(fresh);
        list.setSelectedIndex(profiles.size() - 1);
        name.requestFocusInWindow();
        name.selectAll();
    }

    private void removeSelected() {
        var index = list.getSelectedIndex();
        if (index < 0) {
            return;
        }
        var profile = profiles.get(index);
        var answer = JOptionPane.showConfirmDialog(
            this,
            "Remove " + profile.displayName() + "?",
            "Remove Connection",
            JOptionPane.OK_CANCEL_OPTION
        );
        if (answer != JOptionPane.OK_OPTION) {
            return;
        }
        shown = -1;
        profiles.remove(index);
        removed.add(profile.id());
        typedPasswords.remove(profile.id());
        if (!profiles.isEmpty()) {
            list.setSelectedIndex(Math.min(index, profiles.size() - 1));
        } else {
            showProfile(-1);
        }
    }

    private void copySelected() {
        var index = list.getSelectedIndex();
        if (index < 0) {
            return;
        }
        var profile = read(profiles.get(index));
        var names = new ConnectionProfiles(profileList(), Map.of());
        profiles.addElement(profile.copy(names.freeName(profile.displayName() + " copy")));
        list.setSelectedIndex(profiles.size() - 1);
    }

    private List<ConnectionProfile> profileList() {
        var all = new ArrayList<ConnectionProfile>();
        for (var i = 0; i < profiles.size(); i++) {
            all.add(profiles.get(i));
        }
        return all;
    }

    /**
     * Keeps the profiles, and does with each password what its profile's storage says.
     */
    void accept() {
        if (shown >= 0) {
            profiles.set(shown, read(profiles.get(shown)));
        }
        var edited = original;
        for (var id : removed) {
            edited = edited.without(id);
        }
        for (var profile : profileList()) {
            edited = edited.with(profile);
        }
        try {
            for (var id : removed) {
                Passwords.forget(id);
            }
            for (var profile : profileList()) {
                var typed = typedPasswords.get(profile.id());
                if (typed != null) {
                    Passwords.keep(profile, typed);
                } else if ((profile.passwordStorage() != PasswordStorage.SAVED) && Passwords.isSaved(profile.id())) {
                    Passwords.forget(profile.id());
                }
            }
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "A password could not be saved: " + e.getMessage(), "Passwords", JOptionPane.ERROR_MESSAGE);
        }
        var chosen = list.getSelectedValue();
        result = new Result(edited, (chosen == null) ? null : chosen.id());
        dispose();
    }

    Result result() {
        return result;
    }

    JList<ConnectionProfile> profileListView() {
        return list;
    }

    /**
     * The form's fields, for tests.
     */
    Map<String, JComponent> fields() {
        var fields = new LinkedHashMap<String, JComponent>();
        fields.put("name", name);
        fields.put("kind", kind);
        fields.put("host", host);
        fields.put("port", port);
        fields.put("database", database);
        fields.put("user", user);
        fields.put("password", password);
        fields.put("storage", storage);
        fields.put("url", url);
        fields.put("schema", schema);
        fields.put("readOnly", readOnly);
        fields.put("production", production);
        fields.put("timeLimit", timeLimit);
        fields.put("test", test);
        fields.put("testResult", testResult);
        return fields;
    }

    /**
     * A two-column form: labels on the left, fields on the right, top to bottom.
     *
     * <p>Identity class: it is filled in row by row.
     */
    private static final class FormPanel {
        private final JPanel panel = new JPanel(new GridBagLayout());
        private int row;

        void row(String label, JComponent field) {
            var left = new GridBagConstraints();
            left.gridx = 0;
            left.gridy = row;
            left.anchor = GridBagConstraints.NORTHWEST;
            left.insets = new Insets(6, 10, 2, 8);
            panel.add(new JLabel(label), left);
            var right = new GridBagConstraints();
            right.gridx = 1;
            right.gridy = row;
            right.weightx = 1;
            right.fill = GridBagConstraints.HORIZONTAL;
            right.anchor = GridBagConstraints.WEST;
            right.insets = new Insets(3, 0, 2, 10);
            panel.add(field, right);
            row++;
        }

        JPanel done() {
            var filler = new GridBagConstraints();
            filler.gridy = row;
            filler.weighty = 1;
            panel.add(new JPanel(), filler);
            return panel;
        }
    }
}
