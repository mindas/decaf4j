package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.buildtools.Jdk;
import decaf4j.run.Arguments;
import decaf4j.run.JavaFiles;
import decaf4j.run.RunConfiguration;
import decaf4j.run.RunConfigurations;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Run › Edit Configurations: the project's run configurations in a list, and a form for the one selected. Changes are
 * kept only on OK or Run.
 */
final class RunConfigurationsDialog extends JDialog {

    /**
     * What the user chose: the configurations as edited, and whether to run or debug the selected one; null when
     * cancelled.
     */
    value record Result(RunConfigurations configurations, boolean run, boolean debug) {
    }

    private final Path root;
    private final String newFile;
    private final DefaultListModel<RunConfiguration> model = new DefaultListModel<>();
    private final JList<RunConfiguration> list = new JList<>(model);
    private final JTextField name = new JTextField();
    private final JComboBox<RunConfiguration.Kind> kind = new JComboBox<>(RunConfiguration.Kind.values());
    private final JTextField file = new JTextField();
    private final JTextField mainClass = new JTextField();
    private final JTextField programArguments = new JTextField();
    private final JTextField vmOptions = new JTextField();
    private final JTextField workingDirectory = new JTextField();
    private final JTextField environment = new JTextField();
    private final JComboBox<String> jdk = new JComboBox<>();
    private final JTextField debugAddress = new JTextField();
    private final JTextField tests = new JTextField();
    private final JPanel form = new JPanel(new GridBagLayout());
    private int shown = -1;
    private Result result;

    /**
     * A dialog for a project folder's configurations, selecting {@code selected}; a configuration added with + runs
     * {@code newFile} (relative to the project folder), when it is not null.
     */
    RunConfigurationsDialog(Window owner, Path root, RunConfigurations configurations, String selected, String newFile, List<Jdk> jdks) {
        super(owner, "Run Configurations", ModalityType.APPLICATION_MODAL);
        this.root = root;
        this.newFile = newFile;
        for (var each : configurations.list()) {
            model.addElement(each);
        }
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
                var label = super.getListCellRendererComponent(owner, value, index, selected, focused);
                if (value instanceof RunConfiguration configuration) {
                    setText(configuration.name());
                    setToolTipText(configuration.kind().label());
                }
                return label;
            }
        });
        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showSelected();
            }
        });
        jdk.setEditable(true);
        jdk.addItem("");
        for (var each : jdks) {
            jdk.addItem(each.home().toString());
        }
        kind.addActionListener(_ -> enableFields((RunConfiguration.Kind) kind.getSelectedItem()));
        placeholder(file, "The .java file to run, or a folder of tests, relative to the project folder");
        placeholder(mainClass, "The class the file declares");
        placeholder(programArguments, "As on a command line: quote arguments with spaces");
        placeholder(vmOptions, "Such as -Xmx1g --enable-preview");
        placeholder(workingDirectory, "The project folder (a Maven/Gradle/sbt module's own folder)");
        placeholder(environment, "NAME=value NAME2=\"with spaces\"");
        placeholder(jdk, "JAVA_HOME, else the JDK decaf4j runs on");
        placeholder(debugAddress, "host:port of a JVM started with -agentlib:jdwp=transport=dt_socket,server=y,address=*:5005");
        placeholder(tests, "app.ShopTest; app.ShopTest#sells; app.*: all in the file or folder when blank");
        layOut();
        var shownFirst = (selected == null) ? null : configurations.find(selected);
        var index = (shownFirst == null) ? 0 : configurations.list().indexOf(shownFirst);
        if (!model.isEmpty()) {
            list.setSelectedIndex(Math.max(0, index));
        }
        showSelected();
        setSize(900, 640);
        setLocationRelativeTo(owner);
    }

    /**
     * Shows the dialog and waits for the user; null when they cancelled.
     */
    Result ask() {
        setVisible(true);
        return result;
    }

    private void layOut() {
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        buttons.add(small(Icons.ADD, "Add a configuration", this::add));
        buttons.add(small(Icons.REMOVE, "Remove the configuration", this::removeSelected));
        buttons.add(small(Icons.COPY, "Copy the configuration", this::copySelected));
        var left = new JPanel(new BorderLayout());
        left.add(buttons, BorderLayout.NORTH);
        left.add(new JScrollPane(list), BorderLayout.CENTER);
        left.setPreferredSize(new Dimension(230, 0));

        var row = 0;
        row = field(row, "Name:", name, null);
        row = field(row, "Run as:", kind, null);
        row = field(row, "File:", file, browse(file, false));
        row = field(row, "Tests:", tests, null);
        row = field(row, "Main class:", mainClass, null);
        row = field(row, "Program arguments:", programArguments, null);
        row = field(row, "VM options:", vmOptions, null);
        row = field(row, "Working directory:", workingDirectory, browse(workingDirectory, true));
        row = field(row, "Environment variables:", environment, null);
        row = field(row, "JDK:", jdk, null);
        row = field(row, "Debugger address:", debugAddress, null);
        // A fixed width, as an HTML label works out its height from the width it would take on one line.
        var help = new JLabel("""
            <html><body style="width: 440px">A <b>Java file</b> runs as it is, with the JDK's source launcher \
            (java Hello.java), and needs no build.<br>A <b>Maven/Gradle/sbt module</b> is compiled by the project's own \
            build first, then its main class runs on the classpath the build gives; files under src/test run with the \
            test classpath.<br><b>JUnit tests</b> are compiled the same way and run with the JUnit the project uses: \
            those named, or all in the file or folder.<br><b>Attach to a running JVM</b> runs nothing: Debug attaches the debugger to the JVM \
            listening at the debugger address (localhost:5005 when blank).</html>""");
        Theme.follow(help, () -> help.setForeground(Theme.hint()));
        var constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.gridy = row;
        constraints.gridwidth = 3;
        constraints.weighty = 1;
        constraints.anchor = GridBagConstraints.NORTHWEST;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.insets = new Insets(12, 6, 6, 6);
        form.add(help, constraints);
        form.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));

        var run = new JButton("Run");
        run.addActionListener(_ -> finish(true, false));
        var debug = new JButton("Debug", Icons.DEBUG);
        debug.addActionListener(_ -> finish(false, true));
        var ok = new JButton("OK");
        ok.addActionListener(_ -> finish(false, false));
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        bottom.add(run);
        bottom.add(debug);
        bottom.add(ok);
        bottom.add(cancel);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);

        add(left, BorderLayout.WEST);
        add(form, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
    }

    private int field(int row, String label, JComponent component, JComponent extra) {
        var constraints = new GridBagConstraints();
        constraints.gridy = row;
        constraints.insets = new Insets(3, 6, 3, 6);
        constraints.anchor = GridBagConstraints.WEST;
        form.add(new JLabel(label), constraints);
        constraints.gridx = 1;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.gridwidth = (extra == null) ? 2 : 1;
        form.add(component, constraints);
        if (extra != null) {
            constraints.gridx = 2;
            constraints.weightx = 0;
            constraints.fill = GridBagConstraints.NONE;
            constraints.gridwidth = 1;
            form.add(extra, constraints);
        }
        return row + 1;
    }

    /**
     * Fills the form with the selected configuration, after keeping what the form held for the one before.
     */
    private void showSelected() {
        commit();
        shown = list.getSelectedIndex();
        var enabled = shown >= 0;
        for (var component : form.getComponents()) {
            component.setEnabled(enabled);
        }
        if (!enabled) {
            return;
        }
        var configuration = model.get(shown);
        name.setText(configuration.name());
        kind.setSelectedItem(configuration.kind());
        file.setText(configuration.file());
        mainClass.setText(configuration.mainClass());
        programArguments.setText(configuration.programArguments());
        vmOptions.setText(configuration.vmOptions());
        workingDirectory.setText(configuration.workingDirectory());
        environment.setText(configuration.environment());
        jdk.setSelectedItem(configuration.jdkHome());
        debugAddress.setText(configuration.debugAddress());
        tests.setText(configuration.tests());
        enableFields(configuration.kind());
    }

    /**
     * Enables the fields a kind of configuration uses: the main class only for a module, the tests only to run them, the
     * address only to attach.
     */
    private void enableFields(RunConfiguration.Kind chosen) {
        var attach = chosen == RunConfiguration.Kind.ATTACH;
        for (var each : List.<JComponent>of(file, programArguments, vmOptions, workingDirectory, environment, jdk)) {
            each.setEnabled(!attach);
        }
        programArguments.setEnabled(!attach && (chosen != RunConfiguration.Kind.TEST));
        tests.setEnabled(chosen == RunConfiguration.Kind.TEST);
        mainClass.setEnabled(chosen == RunConfiguration.Kind.BUILD);
        debugAddress.setEnabled(attach);
    }

    /**
     * Keeps what the form holds in the configuration it shows.
     */
    private void commit() {
        if ((shown < 0) || (shown >= model.size())) {
            return;
        }
        var edited = new RunConfiguration(
            name.getText(),
            (RunConfiguration.Kind) kind.getSelectedItem(),
            file.getText(),
            mainClass.getText(),
            programArguments.getText(),
            vmOptions.getText(),
            workingDirectory.getText(),
            environment.getText(),
            Objects.toString(jdk.getEditor().getItem(), ""),
            debugAddress.getText(),
            tests.getText(),
            model.get(shown).temporary()
        );
        if (!edited.equals(model.get(shown))) {
            // One the user edits is one to keep.
            model.set(shown, edited.kept());
        }
    }

    private void add() {
        commit();
        var configurations = edited();
        var fileName = (newFile == null) ? "" : newFile;
        var base = fileName.isEmpty() ? "Unnamed" : Path.of(fileName).getFileName().toString().replaceFirst("\\.java$", "");
        model.addElement(RunConfiguration.of(configurations.freeName(base), RunConfiguration.Kind.SOURCE_FILE, fileName));
        list.setSelectedIndex(model.size() - 1);
        name.requestFocusInWindow();
    }

    private void removeSelected() {
        var index = list.getSelectedIndex();
        if (index < 0) {
            return;
        }
        shown = -1;
        model.remove(index);
        if (!model.isEmpty()) {
            list.setSelectedIndex(Math.min(index, model.size() - 1));
        } else {
            showSelected();
        }
    }

    private void copySelected() {
        commit();
        var index = list.getSelectedIndex();
        if (index < 0) {
            return;
        }
        var original = model.get(index);
        model.addElement(original.withName(edited().freeName(original.name())));
        list.setSelectedIndex(model.size() - 1);
    }

    /**
     * Closes the dialog with the configurations as edited, unless one of them cannot be kept as it is.
     */
    void finish(boolean run, boolean debug) {
        commit();
        var problem = problem();
        if (problem != null) {
            JOptionPane.showMessageDialog(this, problem, "Run Configurations", JOptionPane.ERROR_MESSAGE);
            return;
        }
        var selected = list.getSelectedValue();
        var configurations = new RunConfigurations(edited().list(), (selected == null) ? null : selected.name());
        result = new Result(configurations, run && (selected != null), debug && (selected != null));
        dispose();
    }

    /**
     * What stops the configurations from being kept: a missing or repeated name, environment variables that are not
     * written NAME=value, or a debugger address without a port; null when there is nothing.
     */
    String problem() {
        var names = new HashSet<String>();
        for (var i = 0; i < model.size(); i++) {
            var each = model.get(i);
            if (each.name().isEmpty()) {
                return "Every configuration needs a name.";
            }
            if (!names.add(each.name())) {
                return "Two configurations are called " + each.name() + ".";
            }
            try {
                Arguments.environment(each.environment());
                if (each.kind() == RunConfiguration.Kind.ATTACH) {
                    each.debugPort();
                }
            } catch (IllegalArgumentException e) {
                return each.name() + ": " + e.getMessage() + ".";
            }
        }
        return null;
    }

    private RunConfigurations edited() {
        var configurations = new ArrayList<RunConfiguration>();
        for (var i = 0; i < model.size(); i++) {
            configurations.add(model.get(i));
        }
        return new RunConfigurations(configurations, null);
    }

    /**
     * The result the dialog closed with, for tests.
     */
    Result result() {
        return result;
    }

    /**
     * The form's fields, for tests: name, file, main class, program arguments, VM options, working directory,
     * environment, debugger address, tests.
     */
    List<JTextField> fields() {
        return List.of(name, file, mainClass, programArguments, vmOptions, workingDirectory, environment, debugAddress, tests);
    }

    JComboBox<RunConfiguration.Kind> kindBox() {
        return kind;
    }

    JList<RunConfiguration> configurationList() {
        return list;
    }

    /**
     * Adds a configuration as the + button does, for tests.
     */
    void addConfiguration() {
        add();
    }

    private JButton browse(JTextField target, boolean folders) {
        var button = new JButton("…");
        button.setToolTipText(folders ? "Choose a folder" : "Choose a .java file");
        button.addActionListener(_ -> {
            var current = target.getText().isBlank() ? root : JavaFiles.resolve(root, target.getText());
            var chooser = new JFileChooser(current.toFile());
            if (folders) {
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            } else {
                if (kind.getSelectedItem() == RunConfiguration.Kind.TEST) {
                    chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
                }
                chooser.setFileFilter(new FileNameExtensionFilter("Java sources", "java"));
                if (!target.getText().isBlank()) {
                    chooser.setSelectedFile(new File(current.toString()));
                }
            }
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                target.setText(JavaFiles.relative(root, chooser.getSelectedFile().toPath()));
            }
        });
        return button;
    }

    private static JButton small(Icon icon, String tip, Runnable action) {
        var button = new JButton(icon);
        button.setToolTipText(tip);
        button.setFocusable(false);
        button.addActionListener(_ -> action.run());
        return button;
    }

    private static void placeholder(JComponent component, String text) {
        component.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, text);
    }
}
