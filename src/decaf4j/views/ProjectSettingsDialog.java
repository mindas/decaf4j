package decaf4j.views;

import decaf4j.analysis.Inspection;
import decaf4j.buildtools.Jdk;
import decaf4j.models.IdeSettings;
import decaf4j.models.Library;
import decaf4j.models.ProjectSettings.JarLibrary;
import decaf4j.models.ProjectSettings.LanguageLevel;
import decaf4j.models.ProjectSettings.MavenLibrary;
import decaf4j.models.ProjectSettings.ProjectLibrary;
import decaf4j.models.ProjectSettings;
import decaf4j.models.Work;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * File › Project Settings: the open project's own settings, kept in its {@code .decaf4j/project.json}, a page for each
 * kind in a list on the left. JDK: the runtime JDK programs run on, and the language level files run as they are are
 * compiled for. Libraries: those the Maven or Gradle build gave, as the last import found them, which only the build
 * changes; and those the user adds, by Maven coordinates ({@code group:artifact:version}) or as jar files. Only OK and
 * Apply keep anything; Maven artifacts are resolved once they are kept.
 */
final class ProjectSettingsDialog extends JDialog {

    private static final String JDK_PAGE = "JDK";
    private static final String LIBRARIES_PAGE = "Libraries";
    static final String INSPECTIONS_PAGE = "Inspections";
    static final String BACKGROUND_PAGE = "Background Work";

    /**
     * The oldest language level offered: the oldest release javac compiles for.
     */
    private static final int OLDEST_LEVEL = 8;

    /**
     * Keeps settings the dialog applies; throws, saying why, when they cannot be kept.
     */
    interface Keeper {
        void keep(ProjectSettings settings) throws IOException;
    }

    /**
     * A runtime JDK to choose: none for the default, a JDK found on this machine, or the one the settings name when it
     * is not there.
     */
    private value record JdkChoice(Jdk jdk, String home, String version, String label) {

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * What to choose for a kind of background work: on or off for the project, or, for null, as the IDE's settings say.
     */
    private value record WorkChoice(Boolean on, String label) {

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * A language level to choose.
     */
    private value record LevelChoice(LanguageLevel level, String label) {

        @Override
        public String toString() {
            return label;
        }
    }

    private final Path project;
    private final ProjectSettings original;
    private final Jdk defaultJdk;
    private final Keeper keeper;
    private final DefaultComboBoxModel<JdkChoice> jdkModel = new DefaultComboBoxModel<>();
    private final JComboBox<JdkChoice> jdkBox = new JComboBox<>(jdkModel);
    private final DefaultComboBoxModel<LevelChoice> levelModel = new DefaultComboBoxModel<>();
    private final JComboBox<LevelChoice> levelBox = new JComboBox<>(levelModel);
    private final DefaultListModel<String> importedModel = new DefaultListModel<>();
    private final DefaultListModel<ProjectLibrary> customModel = new DefaultListModel<>();
    private final JList<ProjectLibrary> customList = new JList<>(customModel);
    private final JTextField coordinates = new JTextField();
    private final JCheckBox transitive = new JCheckBox("With its dependencies", true);
    private final JButton remove = new JButton("Remove");
    private final JLabel status = new JLabel(" ");
    private final Map<Inspection, JCheckBox> inspectionBoxes = new EnumMap<>(Inspection.class);
    private final JTextArea inspectionText = new JTextArea(3, 0);
    private final Map<Work, JComboBox<WorkChoice>> workBoxes = new EnumMap<>(Work.class);
    private final JList<String> pages = new JList<>(new String[] {JDK_PAGE, LIBRARIES_PAGE, INSPECTIONS_PAGE, BACKGROUND_PAGE});
    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final String buildLabel;
    private boolean statusIsProblem;

    /**
     * A dialog on a project's settings. {@code installed} are the JDKs found on this machine, {@code defaultJdk} the one
     * programs run on when the project names none; {@code buildLabel} names the project's build tool, or is null when it
     * has none, and {@code imported} are the libraries its last import found.
     */
    ProjectSettingsDialog(Window owner,
                          Path project,
                          ProjectSettings settings,
                          List<Jdk> installed,
                          Jdk defaultJdk,
                          String buildLabel,
                          List<Library> imported,
                          Keeper keeper) {
        super(owner, "Project Settings — " + project.getFileName(), ModalityType.APPLICATION_MODAL);
        this.project = project;
        this.original = settings;
        this.defaultJdk = defaultJdk;
        this.buildLabel = buildLabel;
        this.keeper = keeper;
        var defaultLabel = "Default: JAVA_HOME or decaf4j's JDK" + ((defaultJdk == null) ? "" : " (Java " + defaultJdk.version() + ")");
        jdkModel.addElement(new JdkChoice(null, "", "", defaultLabel));
        var chosen = jdkModel.getElementAt(0);
        for (var jdk : installed) {
            var choice = choice(jdk);
            jdkModel.addElement(choice);
            if (settings.hasJdk() && Path.of(settings.jdkHome()).toAbsolutePath().normalize().equals(jdk.home())) {
                chosen = choice;
            }
        }
        if (settings.hasJdk() && (chosen.jdk() == null)) {
            var there = Jdk.at(Path.of(settings.jdkHome()));
            if (there != null) {
                chosen = choice(there);
            } else {
                var version = settings.jdkVersion().isEmpty() ? "" : "Java " + settings.jdkVersion() + " — ";
                chosen = new JdkChoice(null, settings.jdkHome(), settings.jdkVersion(), version + settings.jdkHome() + " (not found)");
            }
            jdkModel.addElement(chosen);
        }
        jdkModel.setSelectedItem(chosen);
        fillLevels(settings.languageLevel());
        for (var library : Library.sorted(imported)) {
            importedModel.addElement(library.coordinates() + (library.hasSources() ? "" : " — no sources"));
        }
        for (var library : settings.libraries()) {
            customModel.addElement(library);
        }
        layOut();
        jdkBox.addActionListener(_ -> fillLevels(selectedLevel()));
        levelBox.addActionListener(_ -> checkLevel());
        coordinates.addActionListener(_ -> addMaven());
        customList.addListSelectionListener(_ -> remove.setEnabled(customList.getSelectedIndex() >= 0));
        remove.setEnabled(false);
        remove.addActionListener(_ -> removeSelected());
        checkLevel();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                dispose();
            }
        });
        getRootPane().registerKeyboardAction(
            _ -> dispose(),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW
        );
        setSize(860, 560);
        setLocationRelativeTo(owner);
    }

    void ask() {
        setVisible(true);
    }

    private static JdkChoice choice(Jdk jdk) {
        return new JdkChoice(jdk, jdk.home().toString(), jdk.version(), "Java " + jdk.version() + " — " + jdk.home());
    }

    /**
     * The JDK that compiles and runs the project's files: the one chosen, else the default one.
     */
    private Jdk effectiveJdk() {
        var choice = (JdkChoice) jdkBox.getSelectedItem();
        return ((choice == null) || (choice.jdk() == null)) ? defaultJdk : choice.jdk();
    }

    /**
     * Offers the language levels the JDK compiles for, newest first, with preview features for its own release only,
     * keeping {@code keep} selected; a level the JDK cannot compile for is kept in the list, marked so.
     */
    private void fillLevels(LanguageLevel keep) {
        var jdk = effectiveJdk();
        var feature = (jdk == null) ? Runtime.version().feature() : jdk.feature();
        levelModel.removeAllElements();
        levelModel.addElement(new LevelChoice(LanguageLevel.JDK_DEFAULT, "JDK default (" + feature + ")"));
        var choices = new ArrayList<LanguageLevel>();
        choices.add(new LanguageLevel(feature, true));
        for (var release = feature; release >= OLDEST_LEVEL; release--) {
            choices.add(new LanguageLevel(release, false));
        }
        for (var level : choices) {
            levelModel.addElement(new LevelChoice(level, level.label()));
        }
        var selected = levelModel.getElementAt(0);
        for (var i = 0; i < levelModel.getSize(); i++) {
            if (levelModel.getElementAt(i).level().equals(keep)) {
                selected = levelModel.getElementAt(i);
            }
        }
        if (!selected.level().equals(keep)) {
            selected = new LevelChoice(keep, keep.label() + " (not supported by Java " + feature + ")");
            levelModel.insertElementAt(selected, 1);
        }
        levelModel.setSelectedItem(selected);
        checkLevel();
    }

    private LanguageLevel selectedLevel() {
        var choice = (LevelChoice) levelBox.getSelectedItem();
        return (choice == null) ? LanguageLevel.JDK_DEFAULT : choice.level();
    }

    private void checkLevel() {
        var level = selectedLevel();
        var jdk = effectiveJdk();
        if ((jdk == null) || level.isJdkDefault()) {
            showStatus(" ", false);
            return;
        }
        if (level.release() > jdk.feature()) {
            showStatus("Java " + jdk.feature() + " cannot compile for language level " + level.release() + ": choose a newer JDK", true);
        } else if (level.preview() && (level.release() != jdk.feature())) {
            var release = level.release();
            showStatus("Preview features of Java " + release + " need Java " + release + ", not Java " + jdk.feature(), true);
        } else {
            showStatus(" ", false);
        }
    }

    /**
     * The settings as the dialog shows them.
     */
    ProjectSettings settings() {
        var choice = (JdkChoice) jdkBox.getSelectedItem();
        var libraries = new ArrayList<ProjectLibrary>();
        for (var i = 0; i < customModel.getSize(); i++) {
            libraries.add(customModel.getElementAt(i));
        }
        var home = (choice == null) ? "" : choice.home();
        var version = (choice == null) ? "" : choice.version();
        var chosen = original
            .withJdk(home, version)
            .withLanguageLevel(selectedLevel())
            .withLibraries(libraries)
            .withInspections(chosenInspections());
        for (var entry : workBoxes.entrySet()) {
            var picked = (WorkChoice) entry.getValue().getSelectedItem();
            chosen = chosen.withWork(entry.getKey(), (picked == null) ? null : picked.on());
        }
        return chosen;
    }

    /**
     * The inspections the boxes turn on or off unlike their defaults, by their ids, with any the settings named that
     * this decaf4j does not know.
     */
    private Map<String, Boolean> chosenInspections() {
        var chosen = new LinkedHashMap<String, Boolean>();
        for (var entry : original.inspections().entrySet()) {
            if (Inspection.byId(entry.getKey()) == null) {
                chosen.put(entry.getKey(), entry.getValue());
            }
        }
        for (var entry : inspectionBoxes.entrySet()) {
            var inspection = entry.getKey();
            var on = entry.getValue().isSelected();
            if (on != inspection.enabledByDefault()) {
                chosen.put(inspection.id(), on);
            }
        }
        return chosen;
    }

    /**
     * The box that turns an inspection on or off, for tests.
     */
    JCheckBox inspectionBox(Inspection inspection) {
        return inspectionBoxes.get(inspection);
    }

    /**
     * Turns every inspection on or off as it is by default.
     */
    void resetInspections() {
        for (var entry : inspectionBoxes.entrySet()) {
            entry.getValue().setSelected(entry.getKey().enabledByDefault());
        }
    }

    /**
     * Keeps the settings; false, saying why, when they cannot be kept.
     */
    boolean apply() {
        try {
            keeper.keep(settings());
            var mavenCount = settings().mavenLibraries().size();
            showStatus((mavenCount == 0) ? "Applied" : "Applied: Maven resolves the libraries in the background", false);
            return true;
        } catch (IOException e) {
            showStatus("Cannot keep the settings: " + e.getMessage(), true);
            return false;
        }
    }

    void ok() {
        if (apply()) {
            dispose();
        }
    }

    /**
     * Adds the Maven artifact whose coordinates are typed, saying why not when they cannot name one.
     */
    void addMaven() {
        var text = coordinates.getText().strip();
        var problem = MavenLibrary.problem(text);
        if (problem != null) {
            showStatus(problem, true);
            return;
        }
        for (var i = 0; i < customModel.getSize(); i++) {
            if ((customModel.getElementAt(i) instanceof MavenLibrary(var known, _)) && known.equals(text)) {
                showStatus(text + " is in the list already", true);
                return;
            }
        }
        customModel.addElement(new MavenLibrary(text, transitive.isSelected()));
        coordinates.setText("");
        showStatus("Added " + text + ": Maven resolves it once the settings are applied", false);
    }

    /**
     * Asks for a jar file to add, with its sources jar when one lies beside it, named {@code …-sources.jar}.
     */
    private void chooseJar() {
        var chooser = new JFileChooser(project.toFile());
        chooser.setDialogTitle("Add JAR");
        chooser.setFileFilter(new FileNameExtensionFilter("Java archives (*.jar)", "jar"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            addJar(chooser.getSelectedFile().toPath());
        }
    }

    void addJar(Path jar) {
        var name = jar.getFileName().toString();
        if (!Files.isRegularFile(jar) || !name.endsWith(".jar")) {
            showStatus(jar + " is not a jar file", true);
            return;
        }
        var sources = jar.resolveSibling(name.substring(0, name.length() - ".jar".length()) + "-sources.jar");
        var library = JarLibrary.of(project, jar, Files.isRegularFile(sources) ? sources : null);
        for (var i = 0; i < customModel.getSize(); i++) {
            if ((customModel.getElementAt(i) instanceof JarLibrary(var known, _)) && known.equals(library.path())) {
                showStatus(library.path() + " is in the list already", true);
                return;
            }
        }
        customModel.addElement(library);
        showStatus("Added " + library.path() + (library.sources().isEmpty() ? "" : ", with its sources"), false);
    }

    /**
     * Asks for a JDK's home folder to add to the JDKs to choose from, and chooses it.
     */
    private void chooseJdk() {
        var chooser = new JFileChooser();
        chooser.setDialogTitle("Add JDK: choose its home folder");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            addJdk(chooser.getSelectedFile().toPath());
        }
    }

    void addJdk(Path home) {
        var jdk = Jdk.at(home);
        if (jdk == null) {
            // A macOS JDK bundle has its home inside.
            jdk = Jdk.at(home.resolve("Contents/Home"));
        }
        if (jdk == null) {
            showStatus(home + " is not a JDK: it has no bin/java and release file", true);
            return;
        }
        for (var i = 0; i < jdkModel.getSize(); i++) {
            var known = jdkModel.getElementAt(i).jdk();
            if ((known != null) && known.home().equals(jdk.home())) {
                jdkModel.setSelectedItem(jdkModel.getElementAt(i));
                return;
            }
        }
        var choice = choice(jdk);
        jdkModel.addElement(choice);
        jdkModel.setSelectedItem(choice);
    }

    private void removeSelected() {
        var index = customList.getSelectedIndex();
        if (index >= 0) {
            removeCustom(index);
        }
    }

    void removeCustom(int index) {
        var removed = customModel.remove(index);
        showStatus("Removed " + removed.label(), false);
    }

    List<String> jdkLabels() {
        var labels = new ArrayList<String>();
        for (var i = 0; i < jdkModel.getSize(); i++) {
            labels.add(jdkModel.getElementAt(i).label());
        }
        return labels;
    }

    void selectJdk(int index) {
        jdkBox.setSelectedIndex(index);
    }

    List<String> levelLabels() {
        var labels = new ArrayList<String>();
        for (var i = 0; i < levelModel.getSize(); i++) {
            labels.add(levelModel.getElementAt(i).label());
        }
        return labels;
    }

    void selectLevel(LanguageLevel level) {
        for (var i = 0; i < levelModel.getSize(); i++) {
            if (levelModel.getElementAt(i).level().equals(level)) {
                levelBox.setSelectedIndex(i);
            }
        }
    }

    List<String> importedLabels() {
        var labels = new ArrayList<String>();
        for (var i = 0; i < importedModel.getSize(); i++) {
            labels.add(importedModel.getElementAt(i));
        }
        return labels;
    }

    List<String> customLabels() {
        var labels = new ArrayList<String>();
        for (var i = 0; i < customModel.getSize(); i++) {
            labels.add(label(customModel.getElementAt(i)));
        }
        return labels;
    }

    JTextField coordinatesField() {
        return coordinates;
    }

    JCheckBox transitiveBox() {
        return transitive;
    }

    String status() {
        return status.getText();
    }

    boolean statusIsProblem() {
        return statusIsProblem;
    }

    void showPage(String name) {
        pages.setSelectedValue(name, true);
    }

    private static String label(ProjectLibrary library) {
        return switch (library) {
            case MavenLibrary maven -> "Maven: " + maven.label();
            case JarLibrary jar -> "JAR: " + jar.label() + (jar.sources().isEmpty() ? "" : " (with sources)");
        };
    }

    private void showStatus(String text, boolean problem) {
        statusIsProblem = problem;
        status.setText(text);
        status.setForeground(problem ? Theme.problem() : Theme.hint());
    }

    private void layOut() {
        pages.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        pages.setSelectedIndex(0);
        pages.addListSelectionListener(_ -> {
            if (pages.getSelectedValue() != null) {
                cards.show(content, pages.getSelectedValue());
            }
        });
        content.add(jdkPage(), JDK_PAGE);
        content.add(librariesPage(), LIBRARIES_PAGE);
        content.add(inspectionsPage(), INSPECTIONS_PAGE);
        content.add(backgroundPage(), BACKGROUND_PAGE);
        var pageScroll = new JScrollPane(pages);
        pageScroll.setPreferredSize(new Dimension(140, 0));

        var ok = new JButton("OK");
        ok.addActionListener(_ -> ok());
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        var applyButton = new JButton("Apply");
        applyButton.addActionListener(_ -> apply());
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(ok);
        buttons.add(cancel);
        buttons.add(applyButton);
        var bottom = new JPanel(new BorderLayout());
        status.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 0));
        bottom.add(status, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.EAST);
        getRootPane().setDefaultButton(ok);

        add(pageScroll, BorderLayout.WEST);
        add(content, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
    }

    private JPanel jdkPage() {
        var page = new JPanel(new GridBagLayout());
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        var at = new GridBagConstraints();
        at.insets = new Insets(4, 4, 4, 4);
        at.anchor = GridBagConstraints.WEST;
        at.gridy = 0;
        page.add(new JLabel("Runtime JDK:"), at);
        at.fill = GridBagConstraints.HORIZONTAL;
        at.weightx = 1;
        page.add(jdkBox, at);
        at.fill = GridBagConstraints.NONE;
        at.weightx = 0;
        var addJdk = new JButton("Add JDK…");
        addJdk.addActionListener(_ -> chooseJdk());
        page.add(addJdk, at);
        at.gridy = 1;
        page.add(new JLabel("Language level:"), at);
        at.fill = GridBagConstraints.HORIZONTAL;
        page.add(levelBox, at);
        at.gridy = 2;
        at.gridx = 0;
        at.gridwidth = 3;
        at.weightx = 1;
        at.weighty = 1;
        at.anchor = GridBagConstraints.NORTHWEST;
        at.insets = new Insets(14, 4, 4, 4);
        var build = "";
        if (buildLabel != null) {
            build = "<br><br>The " + buildLabel + " build sets its own language level and classpath: those here apply to Java " +
                "files run as they are, not to programs the build compiles.";
        }
        var note = new JLabel(
            "<html>Programs run on the runtime JDK unless their run configuration names another; a " +
                "Maven, Gradle or sbt build compiles them on it too. Java files run as they are are compiled for the " +
                "language level, with preview features on when it has them." + build + "</html>"
        );
        Theme.follow(note, () -> note.setForeground(Theme.hint()));
        page.add(note, at);
        return page;
    }

    private JPanel librariesPage() {
        var page = new JPanel(new BorderLayout(0, 8));
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        var importedPanel = new JPanel(new BorderLayout(0, 4));
        if (buildLabel == null) {
            importedPanel.add(new JLabel("From the build: the project has no Maven, Gradle or sbt build."), BorderLayout.NORTH);
        } else {
            var heading = "From the " + buildLabel + " build, as last imported (Build › Reload Maven/Gradle/sbt Build imports it again):";
            importedPanel.add(new JLabel(heading), BorderLayout.NORTH);
            var importedList = new JList<>(importedModel);
            importedList.setEnabled(false);
            var importedScroll = new JScrollPane(importedList);
            importedScroll.setPreferredSize(new Dimension(0, 150));
            importedPanel.add(importedScroll, BorderLayout.CENTER);
        }

        var customPanel = new JPanel(new BorderLayout(0, 4));
        customPanel.add(new JLabel("Added to the project, for navigation and for Java files run as they are:"), BorderLayout.NORTH);
        customList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        customList.setCellRenderer((list, value, index, selected, focused) -> {
            var renderer = new DefaultListCellRenderer();
            return renderer.getListCellRendererComponent(list, label(value), index, selected, focused);
        });
        customPanel.add(new JScrollPane(customList), BorderLayout.CENTER);
        coordinates.setToolTipText("group:artifact:version, such as com.google.guava:guava:33.4.0-jre");
        coordinates.putClientProperty("JTextField.placeholderText", "group:artifact:version");
        var addButton = new JButton("Add");
        addButton.addActionListener(_ -> addMaven());
        var mavenButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        mavenButtons.add(transitive);
        mavenButtons.add(addButton);
        var mavenRow = new JPanel(new BorderLayout(6, 0));
        mavenRow.add(new JLabel("Maven:"), BorderLayout.WEST);
        mavenRow.add(coordinates, BorderLayout.CENTER);
        mavenRow.add(mavenButtons, BorderLayout.EAST);
        var addJar = new JButton("Add JAR…");
        addJar.addActionListener(_ -> chooseJar());
        var otherButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        otherButtons.add(addJar);
        otherButtons.add(remove);
        var adding = new JPanel(new BorderLayout(0, 6));
        adding.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        adding.add(mavenRow, BorderLayout.NORTH);
        adding.add(otherButtons, BorderLayout.SOUTH);
        customPanel.add(adding, BorderLayout.SOUTH);

        page.add(importedPanel, BorderLayout.NORTH);
        page.add(customPanel, BorderLayout.CENTER);
        return page;
    }

    /**
     * The inspections, by group, each with a box that turns it on or off for the project, and what the one pointed at
     * or focused looks for.
     */
    private JPanel inspectionsPage() {
        var page = new JPanel(new BorderLayout(0, 8));
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        var intro = "What the editor looks for in Java files besides errors, as warnings with fixes that Alt+Enter offers:";
        page.add(new JLabel(intro), BorderLayout.NORTH);
        var list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        var chosen = Inspection.enabled(original.inspections());
        Inspection.Group shown = null;
        for (var inspection : Inspection.values()) {
            if (inspection.group() != shown) {
                shown = inspection.group();
                var heading = new JLabel(shown.title());
                heading.setFont(heading.getFont().deriveFont(Font.BOLD));
                heading.setBorder(BorderFactory.createEmptyBorder((list.getComponentCount() == 0) ? 0 : 10, 0, 2, 0));
                list.add(heading);
            }
            var label = (inspection.since() > 0) ? inspection.title() + " (Java " + inspection.since() + ")" : inspection.title();
            var box = new JCheckBox(label, chosen.contains(inspection));
            box.setToolTipText(inspection.description());
            box.addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent event) {
                    describe(inspection);
                }
            });
            box.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent event) {
                    describe(inspection);
                }
            });
            inspectionBoxes.put(inspection, box);
            list.add(box);
        }
        var scroll = new JScrollPane(list);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        page.add(scroll, BorderLayout.CENTER);

        inspectionText.setEditable(false);
        inspectionText.setLineWrap(true);
        inspectionText.setWrapStyleWord(true);
        inspectionText.setOpaque(false);
        inspectionText.setBorder(BorderFactory.createEmptyBorder(0, 2, 0, 2));
        inspectionText.setText("Point at an inspection to see what it looks for. One that names a Java version is left out for older language levels.");
        var reset = new JButton("Reset to Defaults");
        reset.addActionListener(_ -> resetInspections());
        var resetRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        resetRow.add(reset);
        var bottom = new JPanel(new BorderLayout(8, 0));
        bottom.add(inspectionText, BorderLayout.CENTER);
        bottom.add(resetRow, BorderLayout.EAST);
        page.add(bottom, BorderLayout.SOUTH);
        return page;
    }

    /**
     * The background work the project runs: each kind that can be turned off, on or off for the project or as the IDE's
     * settings have it, with what it is for.
     */
    private JPanel backgroundPage() {
        IdeSettings ide;
        try {
            ide = IdeSettings.load();
        } catch (IOException | RuntimeException _) {
            ide = IdeSettings.DEFAULT;
        }
        var list = new JPanel(new GridBagLayout());
        var place = new GridBagConstraints();
        place.gridx = 0;
        place.gridy = 0;
        place.anchor = GridBagConstraints.WEST;
        place.fill = GridBagConstraints.HORIZONTAL;
        place.weightx = 1;
        var intro = new JLabel("Work decaf4j does on its own, which the Activity Monitor (Window › Activity Monitor) shows the CPU of:");
        intro.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));
        list.add(intro, place);
        for (var work : Work.switchables()) {
            var box = new JComboBox<WorkChoice>();
            var ideSays = ide.runs(work) ? "on" : "off";
            box.addItem(new WorkChoice(null, "As in IDE settings (" + ideSays + ")"));
            box.addItem(new WorkChoice(true, "On"));
            box.addItem(new WorkChoice(false, "Off"));
            var on = original.work().get(work);
            if (on == null) {
                box.setSelectedIndex(0);
            } else {
                box.setSelectedIndex(on ? 1 : 2);
            }
            workBoxes.put(work, box);
            var row = new JPanel(new BorderLayout(12, 0));
            var name = new JLabel(work.label());
            name.setFont(name.getFont().deriveFont(Font.BOLD));
            row.add(name, BorderLayout.WEST);
            row.add(box, BorderLayout.EAST);
            place.gridy++;
            place.insets = new Insets(10, 0, 2, 0);
            list.add(row, place);
            var description = new JTextArea(work.description());
            description.setEditable(false);
            description.setLineWrap(true);
            description.setWrapStyleWord(true);
            description.setOpaque(false);
            description.setFocusable(false);
            place.gridy++;
            place.insets = new Insets(0, 0, 0, 0);
            list.add(description, place);
        }
        place.gridy++;
        place.weighty = 1;
        list.add(new JPanel(), place);
        var page = new JPanel(new BorderLayout());
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        page.add(list, BorderLayout.CENTER);
        return page;
    }

    /**
     * The choice of a kind of background work, for tests.
     */
    JComboBox<?> workBox(Work work) {
        return workBoxes.get(work);
    }

    private void describe(Inspection inspection) {
        inspectionText.setText(inspection.title() + ": " + inspection.description());
    }
}
