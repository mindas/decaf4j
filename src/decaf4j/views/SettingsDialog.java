package decaf4j.views;

import com.google.common.html.HtmlEscapers;
import decaf4j.models.Document;
import decaf4j.models.IdeSettings;
import decaf4j.models.IdeSettings.FontChoice;
import decaf4j.models.IdeSettings.ReopenProjects;
import decaf4j.models.Pos;
import decaf4j.models.Work;
import decaf4j.views.ColorScheme.Group;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JColorChooser;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.WindowConstants;

/**
 * File › Settings: the IDE's own settings, the same in every project, a page for each kind in a list on the left.
 * Editor Colours: the colour scheme the editor is drawn in (and the names of files by their git status), chosen among
 * the built-in schemes and the user's own, and the colours of the user's own schemes, edited one by one; a built-in
 * scheme cannot change, so a colour changed in one goes into a copy of it. Fonts: the interface and the editor font,
 * on a {@link FontsPage}. Keymap: the keys of each action, on a {@link KeymapPage}. Terminal: whether a project's
 * terminal tabs come back with it. System: whether decaf4j asks before it ends.
 *
 * <p>The colour scheme and the fonts chosen show at once, in a sample here and in every window; keys change when they
 * are applied. Cancel puts back what was in use, and only OK and Apply keep anything.
 */
final class SettingsDialog extends JDialog {

    private static final String EDITOR_COLOURS = "Editor Colours";
    private static final String FONTS = "Fonts";
    private static final String KEYMAP = "Keymap";
    static final String CODE_STYLE = "Code Style";
    static final String IMPORTS = "Imports";
    static final String CODE_EDITING = "Code Editing";
    static final String TERMINAL = "Terminal";
    static final String SYSTEM = "System";
    static final String BACKGROUND = "Background Work";

    private static final String SAMPLE = """
        /**
         * Says hello to whoever is named.
         */
        public class Greeter {
            @Deprecated
            private static final int TIMES = 3;

            public static void main(String[] args) {
                // Greet each name a few times.
                for (var name : args) {
                    greet(name, TIMES);
                }
            }

            static void greet(String name, int times) {
                System.out.println("Hello, " + name + "!".repeat(times));
            }
        }
        """;

    /**
     * A row of the list of colours: the heading of a group, or a colour.
     */
    private sealed interface Row {
    }

    private value record GroupRow(Group group) implements Row {
    }

    private value record ColorRow(Key key) implements Row {
    }

    private final ColorSchemes schemes;
    private IdeSettings settings;
    private final DefaultComboBoxModel<ColorScheme> schemeModel = new DefaultComboBoxModel<>();
    private final JComboBox<ColorScheme> schemeBox = new JComboBox<>(schemeModel);
    private final JButton duplicate = new JButton("Duplicate…");
    private final JButton delete = new JButton("Delete");
    private final DefaultListModel<Row> rowModel = new DefaultListModel<>();
    private final JList<Row> rows = new JList<>(rowModel);
    private final JTextField hexField = new JTextField(8);
    private final JButton change = new JButton("Change…");
    private final JLabel status = new JLabel(" ");
    private final EditorTab sample;
    private final KeymapPage keymapPage;
    private final FontsPage fontsPage;
    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final CodeStylePage codeStylePage;
    private final ImportsPage importsPage;
    private final JList<String> pages = new JList<>(new String[] {
        EDITOR_COLOURS,
        FONTS,
        KEYMAP,
        CODE_STYLE,
        IMPORTS,
        CODE_EDITING,
        TERMINAL,
        BACKGROUND,
        SYSTEM
    });
    private final JCheckBox documentationOnHover = new JCheckBox("Show a name's documentation when the mouse rests on it");
    private final JCheckBox parametersAsTyped = new JCheckBox("Show a call's parameters as its arguments are typed");
    private final JSpinner historyDays = new JSpinner(new SpinnerNumberModel(1, 1, IdeSettings.MAX_HISTORY_DAYS, 1));
    private final JCheckBox confirmExit = new JCheckBox("Confirm before exiting decaf4j");

    /**
     * Which projects open at the start, in the order of {@link ReopenProjects}.
     */
    private final JComboBox<String> reopenProjects = new JComboBox<>(new String[] {
        "The projects that were open when it ended",
        "Only the project used last",
        "No project"
    });
    private final Map<Work, JCheckBox> workBoxes = new EnumMap<>(Work.class);
    private final JTextField setupCommand = new JTextField();
    private final JCheckBox reopenTerminals = new JCheckBox("Open a project's terminal tabs again when it opens again");
    private final JCheckBox agentsInEditor = new JCheckBox("Open agents' terminals among the editor's tabs");
    private boolean statusIsProblem;

    /**
     * Whether the combo box is being changed by the dialog, not by the user.
     */
    private boolean updating;

    /**
     * The scheme in use when the dialog opened or was last applied, put back on Cancel.
     */
    private ColorScheme applied;

    /**
     * The fonts in use when the dialog opened or was last applied, put back on Cancel.
     */
    private FontChoice appliedInterfaceFont;

    private FontChoice appliedEditorFont;

    /**
     * Whether OK or Cancel closed the dialog, after which fonts chosen are no longer put in use.
     */
    private boolean closed;

    /**
     * The names of the user's schemes changed or added since they were last kept.
     */
    private final Set<String> changed = new HashSet<>();

    /**
     * The user's schemes deleted since the last time the schemes were kept.
     */
    private final List<ColorScheme> deleted = new ArrayList<>();

    SettingsDialog(Window owner, ColorSchemes schemes, IdeSettings settings) {
        super(owner, "Settings", ModalityType.APPLICATION_MODAL);
        this.schemes = schemes;
        this.settings = settings;
        applied = Theme.scheme();
        updating = true;
        var found = false;
        for (var scheme : schemes.all()) {
            if (scheme.name().equals(applied.name())) {
                // The scheme in use, as it is in use, even if its file has changed since.
                schemeModel.addElement(applied);
                found = true;
            } else {
                schemeModel.addElement(scheme);
            }
        }
        if (!found) {
            schemeModel.addElement(applied);
        }
        schemeModel.setSelectedItem(applied);
        updating = false;
        var problems = schemes.problems();
        if (!problems.isEmpty()) {
            statusIsProblem = true;
            status.setText(String.join("; ", problems));
        }
        for (var group : Group.values()) {
            rowModel.addElement(new GroupRow(group));
            for (var key : Key.values()) {
                if (key.group() == group) {
                    rowModel.addElement(new ColorRow(key));
                }
            }
        }
        sample = sampleTab();
        keymapPage = new KeymapPage(Keymap.current(), this::showStatus);
        appliedInterfaceFont = Theme.interfaceFont();
        appliedEditorFont = Theme.editorFontChoice();
        fontsPage = new FontsPage(appliedInterfaceFont, appliedEditorFont, sampleTab(), this::fontsChosen);
        codeStylePage = new CodeStylePage(settings.javaStyle(), previewTab("Sample.java", CodeStylePage.SAMPLE));
        importsPage = new ImportsPage(settings.importStyle(), settings.foldImports(), previewTab("Sample.java", ""));
        reopenTerminals.setSelected(settings.reopenTerminals());
        agentsInEditor.setSelected(settings.agentsInEditor());
        documentationOnHover.setSelected(settings.insight().documentationOnHover());
        parametersAsTyped.setSelected(settings.insight().parametersAsTyped());
        historyDays.setValue(settings.historyDays());
        confirmExit.setSelected(settings.confirmExit());
        reopenProjects.setSelectedIndex(settings.reopenProjects().ordinal());
        for (var work : Work.switchables()) {
            workBoxes.put(work, new JCheckBox(work.label(), settings.runs(work)));
        }
        layOut();
        schemeBox.addActionListener(_ -> {
            if (!updating && (schemeBox.getSelectedItem() instanceof ColorScheme scheme)) {
                choose(scheme);
            }
        });
        rows.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showSelectedColor();
            }
        });
        rows.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) {
                    pickColor();
                }
            }
        });
        rows.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "pick");
        rows.getActionMap().put("pick", action(this::pickColor));
        hexField.addActionListener(_ -> typedHex());
        change.addActionListener(_ -> pickColor());
        duplicate.addActionListener(_ -> askToDuplicate());
        delete.addActionListener(_ -> deleteSelected());
        rows.setSelectedIndex(1);
        showScheme();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent event) {
                // The caret was put on its line before the sample had a height, which scrolled it down.
                sample.editor().scrollRectToVisible(new Rectangle(0, 0, 1, 1));
            }

            @Override
            public void windowClosing(WindowEvent event) {
                cancel();
            }
        });
        getRootPane().registerKeyboardAction(
            _ -> cancel(),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW
        );
        setSize(1180, 800);
        setLocationRelativeTo(owner);
    }

    void ask() {
        setVisible(true);
    }

    List<String> schemeNames() {
        var names = new ArrayList<String>();
        for (var i = 0; i < schemeModel.getSize(); i++) {
            names.add(schemeModel.getElementAt(i).name());
        }
        return names;
    }

    String selectedScheme() {
        return selected().name();
    }

    /**
     * Chooses a scheme as the user would in the combo box.
     */
    void selectScheme(String name) {
        for (var i = 0; i < schemeModel.getSize(); i++) {
            if (schemeModel.getElementAt(i).name().equals(name)) {
                schemeBox.setSelectedIndex(i);
                return;
            }
        }
        throw new IllegalArgumentException("No scheme named " + name);
    }

    /**
     * Selects a colour in the list, as the user would.
     */
    void selectColor(Key key) {
        rows.setSelectedValue(new ColorRow(key), true);
    }

    JTextField hexField() {
        return hexField;
    }

    JButton deleteButton() {
        return delete;
    }

    String status() {
        return status.getText();
    }

    EditorTab sample() {
        return sample;
    }

    KeymapPage keymapPage() {
        return keymapPage;
    }

    FontsPage fontsPage() {
        return fontsPage;
    }

    CodeStylePage codeStylePage() {
        return codeStylePage;
    }

    ImportsPage importsPage() {
        return importsPage;
    }

    JCheckBox reopenTerminalsBox() {
        return reopenTerminals;
    }

    JCheckBox agentsInEditorBox() {
        return agentsInEditor;
    }

    /**
     * The box that turns a kind of background work on or off, for tests.
     */
    JCheckBox workBox(Work work) {
        return workBoxes.get(work);
    }

    JCheckBox documentationOnHoverBox() {
        return documentationOnHover;
    }

    JCheckBox parametersAsTypedBox() {
        return parametersAsTyped;
    }

    JSpinner historyDaysField() {
        return historyDays;
    }

    JCheckBox confirmExitBox() {
        return confirmExit;
    }

    JComboBox<String> reopenProjectsBox() {
        return reopenProjects;
    }

    /**
     * Shows a page, as clicking its name in the list on the left does.
     */
    void showPage(String name) {
        pages.setSelectedValue(name, true);
    }

    /**
     * Gives a colour of the selected scheme a new value, as the colour chooser does; in a built-in scheme, in a copy
     * of it.
     */
    void setColor(Key key, Color color) {
        var scheme = selected();
        if (scheme.builtIn()) {
            var copy = scheme.copy(freeName(scheme.name() + " copy"));
            add(copy);
            showStatus(scheme.name() + " comes with decaf4j and cannot change, so the change is in a copy of it: " + copy.name(), false);
            scheme = copy;
        } else {
            showStatus(" ", false);
        }
        replace(scheme, scheme.with(key, color));
    }

    /**
     * Adds a copy of the selected scheme under a new name and chooses it; says what is wrong with the name instead, when
     * something is.
     */
    String duplicate(String name) {
        var trimmed = name.strip();
        if (trimmed.isEmpty()) {
            return "A scheme needs a name";
        }
        if (!isFree(trimmed)) {
            return "There is a scheme named " + trimmed + " already";
        }
        add(selected().copy(trimmed));
        showStatus(" ", false);
        return null;
    }

    /**
     * Deletes the selected scheme, one of the user's own, and chooses the built-in one it is most like.
     */
    void deleteSelected() {
        var scheme = selected();
        if (scheme.builtIn()) {
            return;
        }
        deleted.add(scheme);
        changed.remove(scheme.name());
        var fallback = scheme.isDark() ? ColorSchemes.DARK : ColorSchemes.LIGHT;
        updating = true;
        schemeModel.removeElement(scheme);
        updating = false;
        selectScheme(fallback.name());
    }

    /**
     * Keeps the schemes as they are and the settings with the one chosen; says what went wrong in the status line and
     * returns false when something could not be written.
     */
    boolean apply() {
        try {
            for (var scheme : deleted) {
                schemes.delete(scheme);
            }
            deleted.clear();
            for (var i = 0; i < schemeModel.getSize(); i++) {
                var scheme = schemeModel.getElementAt(i);
                if (changed.contains(scheme.name())) {
                    schemes.save(scheme);
                }
            }
            changed.clear();
            var keys = new TreeMap<String, List<String>>(keymapPage.keymap().overrides());
            for (var entry : settings.keymap().entrySet()) {
                // Keys a later version gave actions this one does not have stay in the file.
                if (IdeAction.byId(entry.getKey()) == null) {
                    keys.put(entry.getKey(), entry.getValue());
                }
            }
            settings = settings.withColorScheme(selected().name())
                .withKeymap(keys)
                .withInterfaceFont(fontsPage.interfaceFont())
                .withEditorFont(fontsPage.editorFont())
                .withJavaStyle(codeStylePage.style())
                .withImportStyle(importsPage.style())
                .withFoldImports(importsPage.foldBox().isSelected())
                .withReopenTerminals(reopenTerminals.isSelected())
                .withAgentsInEditor(agentsInEditor.isSelected())
                .withInsight(new IdeSettings.CodeInsight(documentationOnHover.isSelected(), parametersAsTyped.isSelected()))
                .withHistoryDays((Integer) historyDays.getValue())
                .withConfirmExit(confirmExit.isSelected())
                .withReopenProjects(ReopenProjects.values()[reopenProjects.getSelectedIndex()]);
            for (var entry : workBoxes.entrySet()) {
                settings = settings.withWork(entry.getKey(), entry.getValue().isSelected());
            }
            settings.save();
            IdeFrame.backgroundChanged();
            CodeStyles.setUp(settings);
            applied = selected();
            appliedInterfaceFont = fontsPage.interfaceFont();
            appliedEditorFont = fontsPage.editorFont();
            if (!Theme.interfaceFont().equals(appliedInterfaceFont) || !Theme.editorFontChoice().equals(appliedEditorFont)) {
                // Chosen so lately that they are not in use yet.
                Theme.useFonts(appliedInterfaceFont, appliedEditorFont);
            }
            Keymap.use(keymapPage.keymap());
            return true;
        } catch (IOException e) {
            showStatus("Cannot keep the settings: " + e.getMessage(), true);
            return false;
        }
    }

    void ok() {
        if (apply()) {
            closed = true;
            dispose();
        }
    }

    /**
     * Closes the dialog, putting back the scheme and the fonts that were in use.
     */
    void cancel() {
        if (Theme.scheme() != applied) {
            Theme.use(applied);
        }
        if (!Theme.interfaceFont().equals(appliedInterfaceFont) || !Theme.editorFontChoice().equals(appliedEditorFont)) {
            Theme.useFonts(appliedInterfaceFont, appliedEditorFont);
        }
        closed = true;
        dispose();
    }

    /**
     * Puts the fonts chosen on the Fonts page in use. Later, as the change lays every window out again, which must not
     * happen while the combo box that was changed is still handling its event.
     */
    private void fontsChosen(FontsPage page) {
        SwingUtilities.invokeLater(() -> {
            if (!closed) {
                Theme.useFonts(page.interfaceFont(), page.editorFont());
            }
        });
    }

    private ColorScheme selected() {
        return (ColorScheme) schemeModel.getSelectedItem();
    }

    private void choose(ColorScheme scheme) {
        Theme.use(scheme);
        showScheme();
    }

    private void showScheme() {
        var scheme = selected();
        delete.setEnabled(!scheme.builtIn());
        rows.repaint();
        showSelectedColor();
    }

    private void showSelectedColor() {
        if (rows.getSelectedValue() instanceof ColorRow(var key)) {
            hexField.setText(ColorScheme.hex(selected().color(key)));
            hexField.setEnabled(true);
            change.setEnabled(true);
        } else {
            hexField.setText("");
            hexField.setEnabled(false);
            change.setEnabled(false);
        }
    }

    private void pickColor() {
        if (rows.getSelectedValue() instanceof ColorRow(var key)) {
            var picked = JColorChooser.showDialog(this, key.group().label() + ": " + key.label(), selected().color(key));
            if (picked != null) {
                setColor(key, new Color(picked.getRGB() & 0xFFFFFF));
            }
        }
    }

    private void typedHex() {
        if (rows.getSelectedValue() instanceof ColorRow(var key)) {
            var color = ColorScheme.parseHex(hexField.getText());
            if (color == null) {
                showStatus(hexField.getText().strip() + " is not a colour: write one as #RRGGBB, such as #212020", true);
                return;
            }
            setColor(key, color);
        }
    }

    private void askToDuplicate() {
        var name = (String) JOptionPane.showInputDialog(
            this,
            "Name of the new scheme:",
            "Duplicate Scheme",
            JOptionPane.PLAIN_MESSAGE,
            null,
            null,
            freeName(selected().name() + " copy")
        );
        if (name != null) {
            var problem = duplicate(name);
            if (problem != null) {
                showStatus(problem, true);
            }
        }
    }

    /**
     * Adds one of the user's schemes after the others and chooses it.
     */
    private void add(ColorScheme scheme) {
        updating = true;
        schemeModel.addElement(scheme);
        schemeModel.setSelectedItem(scheme);
        updating = false;
        changed.add(scheme.name());
        choose(scheme);
    }

    private void replace(ColorScheme old, ColorScheme scheme) {
        var index = schemeModel.getIndexOf(old);
        updating = true;
        schemeModel.insertElementAt(scheme, index);
        schemeModel.setSelectedItem(scheme);
        schemeModel.removeElement(old);
        updating = false;
        changed.add(scheme.name());
        choose(scheme);
    }

    private boolean isFree(String name) {
        for (var each : schemeNames()) {
            if (each.equalsIgnoreCase(name)) {
                return false;
            }
        }
        return true;
    }

    private String freeName(String base) {
        var name = base;
        for (var n = 2; !isFree(name); n++) {
            name = base + " " + n;
        }
        return name;
    }

    private void showStatus(String text, boolean problem) {
        statusIsProblem = problem;
        status.setText(text);
        status.setForeground(problem ? Theme.problem() : Theme.hint());
    }

    /**
     * The background work every project runs unless its own settings say otherwise, each kind with what it is for.
     */
    private JComponent backgroundPage() {
        var list = new JPanel(new GridBagLayout());
        var place = new GridBagConstraints();
        place.gridx = 0;
        place.gridy = 0;
        place.anchor = GridBagConstraints.WEST;
        place.fill = GridBagConstraints.HORIZONTAL;
        place.weightx = 1;
        var intro = new JLabel("""
            <html>Work decaf4j does on its own, in every project whose settings (File › Project Settings › Background Work)
            leave it to these. Window › Activity Monitor shows the CPU each kind uses.</html>""");
        intro.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));
        list.add(intro, place);
        for (var work : Work.switchables()) {
            place.gridy++;
            place.insets = new Insets(8, 0, 0, 0);
            list.add(workBoxes.get(work), place);
            var description = new JLabel("<html>" + HtmlEscapers.htmlEscaper().escape(work.description()) + "</html>");
            description.setForeground(Theme.hint());
            place.gridy++;
            place.insets = new Insets(0, 24, 0, 0);
            list.add(description, place);
        }
        place.gridy++;
        place.weighty = 1;
        list.add(Box.createGlue(), place);
        var page = new JPanel(new BorderLayout());
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        page.add(list, BorderLayout.CENTER);
        return page;
    }

    /**
     * The Code Editing page: what the editor shows about the code by itself, and how long local history is kept.
     */
    private JComponent codeEditingPage() {
        var hint = new JLabel("<html>Each also shows when asked for, by the keys of Quick Documentation and Parameter Info.</html>");
        hint.setForeground(Theme.hint());
        var historyRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        historyRow.add(new JLabel("Keep local history for "));
        historyRow.add(historyDays);
        historyRow.add(new JLabel(" days"));
        var historyHint = new JLabel("""
            <html>Local history keeps what each file of a project was before it changed, in decaf4j or by any other program,
            in decaf4j's own cache folder and apart from git. Background Work turns it off.</html>""");
        historyHint.setForeground(Theme.hint());
        var choices = new JPanel(new GridBagLayout());
        var at = new GridBagConstraints();
        at.gridx = 0;
        at.fill = GridBagConstraints.HORIZONTAL;
        at.weightx = 1;
        at.anchor = GridBagConstraints.NORTHWEST;
        at.insets = new Insets(0, 0, 8, 0);
        choices.add(documentationOnHover, at);
        choices.add(parametersAsTyped, at);
        choices.add(hint, at);
        at.insets = new Insets(12, 0, 8, 0);
        choices.add(historyRow, at);
        at.insets = new Insets(0, 0, 8, 0);
        choices.add(historyHint, at);
        var page = new JPanel(new BorderLayout());
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        page.add(choices, BorderLayout.NORTH);
        return page;
    }

    /**
     * The System page: whether decaf4j asks before it ends, and which projects it opens when it starts, as IntelliJ
     * IDEA's System Settings have them.
     */
    private JComponent systemPage() {
        var hint = new JLabel("""
            <html>When on, File › Exit and closing the last window ask first whether decaf4j should end, saying how many
            terminals are still running. Choosing <i>Don't ask again</i> there turns this off.</html>""");
        hint.setForeground(Theme.hint());
        var reopenRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        reopenRow.add(new JLabel("When decaf4j starts, open: "));
        reopenRow.add(reopenProjects);
        var reopenHint = new JLabel("""
            <html>The project used last is the one whose window was in front last. Projects named when decaf4j is started
            are opened instead, whatever this says.</html>""");
        reopenHint.setForeground(Theme.hint());
        var choices = new JPanel(new GridBagLayout());
        var at = new GridBagConstraints();
        at.gridx = 0;
        at.fill = GridBagConstraints.HORIZONTAL;
        at.weightx = 1;
        at.anchor = GridBagConstraints.NORTHWEST;
        at.insets = new Insets(0, 0, 8, 0);
        choices.add(confirmExit, at);
        choices.add(hint, at);
        at.insets = new Insets(8, 0, 8, 0);
        choices.add(reopenRow, at);
        at.insets = new Insets(0, 0, 8, 0);
        choices.add(reopenHint, at);
        var page = new JPanel(new BorderLayout());
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        page.add(choices, BorderLayout.NORTH);
        return page;
    }

    /**
     * The Terminal page: whether a project's terminal tabs come back with it, where agents' terminals open, and how to
     * let agents drive decaf4j.
     */
    private JComponent terminalPage() {
        var hint = new JLabel("""
            <html>When a project's window closes, its terminal tabs are kept with the lines they show. When the project
            opens again, each comes back under those lines: a shell in the folder it was in, with the program it was
            running typed at its prompt, to run again or not; an agent running again where it left off. The programs
            themselves end when the window closes. Turned off, a project opens with no terminals.</html>""");
        hint.setForeground(Theme.hint());
        var placeHint = new JLabel("""
            <html>An agent's terminal, started from the Worktrees tool window or by another agent, opens among the
            editor's tabs, where it has room; turned off, it opens in the Terminal tool window. Any terminal moves between
            the two with Move to Editor and Move to Terminal Tool Window, in its tab's menu.</html>""");
        placeHint.setForeground(Theme.hint());
        var choices = new JPanel(new GridBagLayout());
        var at = new GridBagConstraints();
        at.gridx = 0;
        at.fill = GridBagConstraints.HORIZONTAL;
        at.weightx = 1;
        at.anchor = GridBagConstraints.NORTHWEST;
        at.insets = new Insets(0, 0, 8, 0);
        choices.add(reopenTerminals, at);
        choices.add(hint, at);
        at.insets = new Insets(8, 0, 8, 0);
        choices.add(agentsInEditor, at);
        at.insets = new Insets(0, 0, 8, 0);
        choices.add(placeHint, at);
        var page = new JPanel(new BorderLayout(0, 16));
        page.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        page.add(choices, BorderLayout.NORTH);
        page.add(agentsSection(), BorderLayout.CENTER);
        return page;
    }

    /**
     * How to let Claude Code in decaf4j's terminals drive decaf4j: the command that adds decaf4j's MCP server to it,
     * to copy, or to have typed in a terminal and run there.
     */
    private JComponent agentsSection() {
        var title = new JLabel("Agents driving decaf4j");
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        var hint = new JLabel("""
            <html>An agent running in decaf4j's terminals, such as Claude Code, can drive decaf4j through its tools: make
            worktrees and start subagents in them, read and answer them, review, commit and merge their work, open files,
            read problems, run configurations and use git. Merging, pushing, pull requests and removing worktrees ask you
            first. Claude Code needs to be told once, with this command:</html>""");
        hint.setForeground(Theme.hint());
        setupCommand.setEditable(false);
        setupCommand.setText(AgentTools.setupCommand());
        var copy = new JButton("Copy");
        copy.addActionListener(_ -> {
            var selection = new StringSelection(setupCommand.getText());
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, null);
        });
        var typeIt = new JButton("Type It in a Terminal");
        typeIt.setToolTipText("Opens a terminal with the command typed at its prompt, to run with Enter");
        typeIt.setEnabled(getOwner() instanceof IdeFrame);
        typeIt.addActionListener(_ -> {
            if (getOwner() instanceof IdeFrame frame) {
                frame.typeAgentSetup();
            }
        });
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.add(copy);
        buttons.add(Box.createHorizontalStrut(6));
        buttons.add(typeIt);
        var section = new JPanel(new GridBagLayout());
        var at = new GridBagConstraints();
        at.gridx = 0;
        at.fill = GridBagConstraints.HORIZONTAL;
        at.weightx = 1;
        at.anchor = GridBagConstraints.NORTHWEST;
        at.insets = new Insets(0, 0, 6, 0);
        section.add(title, at);
        section.add(hint, at);
        section.add(setupCommand, at);
        at.fill = GridBagConstraints.NONE;
        section.add(buttons, at);
        at.weighty = 1;
        section.add(Box.createGlue(), at);
        return section;
    }

    JTextField setupCommandField() {
        return setupCommand;
    }

    private void layOut() {
        pages.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        pages.setSelectedIndex(0);
        pages.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        content.add(colorsPage(), EDITOR_COLOURS);
        content.add(fontsPage, FONTS);
        content.add(keymapPage, KEYMAP);
        content.add(codeStylePage, CODE_STYLE);
        content.add(importsPage, IMPORTS);
        content.add(codeEditingPage(), CODE_EDITING);
        content.add(terminalPage(), TERMINAL);
        content.add(backgroundPage(), BACKGROUND);
        content.add(systemPage(), SYSTEM);
        pages.addListSelectionListener(_ -> {
            if (pages.getSelectedValue() != null) {
                cards.show(content, pages.getSelectedValue());
            }
        });
        var pageScroll = new JScrollPane(pages);
        pageScroll.setPreferredSize(new Dimension(170, 0));

        var ok = new JButton("OK");
        ok.addActionListener(_ -> ok());
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> cancel());
        var applyButton = new JButton("Apply");
        applyButton.addActionListener(_ -> apply());
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(ok);
        buttons.add(cancel);
        buttons.add(applyButton);
        var bottom = new JPanel(new BorderLayout());
        status.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 0));
        Theme.follow(status, () -> status.setForeground(statusIsProblem ? Theme.problem() : Theme.hint()));
        bottom.add(status, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.EAST);
        getRootPane().setDefaultButton(ok);

        add(pageScroll, BorderLayout.WEST);
        add(content, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
    }

    private JPanel colorsPage() {
        var top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("Scheme:"));
        schemeBox.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof ColorScheme scheme) {
                    setText(scheme.builtIn() ? scheme.name() : scheme.name() + "  (yours)");
                }
                return this;
            }
        });
        schemeBox.setPrototypeDisplayValue(ColorSchemes.HIGH_CONTRAST.copy("A rather long scheme name"));
        top.add(schemeBox);
        top.add(duplicate);
        top.add(delete);

        rows.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        rows.setCellRenderer(new RowRenderer());
        var editing = new JPanel(new FlowLayout(FlowLayout.LEFT));
        editing.add(new JLabel("Colour:"));
        editing.add(hexField);
        editing.add(change);
        var left = new JPanel(new BorderLayout());
        left.add(new JScrollPane(rows), BorderLayout.CENTER);
        left.add(editing, BorderLayout.SOUTH);
        left.setPreferredSize(new Dimension(330, 0));
        left.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 8));

        var samples = new JPanel(new BorderLayout());
        samples.add(new OutputSample(), BorderLayout.CENTER);
        samples.add(new FileStatusSample(), BorderLayout.EAST);
        var preview = new JPanel(new BorderLayout());
        preview.add(sample, BorderLayout.CENTER);
        preview.add(samples, BorderLayout.SOUTH);

        var page = new JPanel(new BorderLayout());
        page.setBorder(BorderFactory.createEmptyBorder(4, 8, 0, 8));
        page.add(top, BorderLayout.NORTH);
        page.add(left, BorderLayout.WEST);
        page.add(preview, BorderLayout.CENTER);
        return page;
    }

    /**
     * An editor holding a sample class, with a breakpoint, a conditional one and the line a program stopped at, drawn
     * in the scheme in use as every editor is.
     */
    private static EditorTab sampleTab() {
        var document = Document.fromText(new Document.Text(SAMPLE, StandardCharsets.UTF_8, false));
        var tab = new EditorTab(Path.of("Greeter.java"), document, new SampleHost());
        tab.setBreakpoints(Map.of(10, "args.length > 1", 16, ""));
        tab.setExecutionLine(11);
        tab.editor().moveCaretTo(new Pos(14, 4));
        return tab;
    }

    /**
     * A read-only editor showing a Java sample, as the Code Style and Imports pages preview their settings in.
     */
    private static EditorTab previewTab(String name, String text) {
        var document = Document.fromText(new Document.Text(text, StandardCharsets.UTF_8, false));
        return new EditorTab(Path.of(name), document, new SampleHost());
    }

    private static Action action(Runnable run) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                run.run();
            }
        };
    }

    /**
     * The list's rows: a group's name in bold, a colour with a swatch of it in the scheme chosen.
     */
    private final class RowRenderer extends DefaultListCellRenderer {

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean focused) {
            var group = value instanceof GroupRow;
            super.getListCellRendererComponent(list, value, index, isSelected && !group, focused && !group);
            switch (value) {
                case GroupRow(var each) -> {
                    setText(each.label());
                    setFont(getFont().deriveFont(Font.BOLD));
                    setIcon(null);
                    setBorder(BorderFactory.createEmptyBorder((index == 0) ? 2 : 10, 4, 2, 4));
                }
                case ColorRow(var key) -> {
                    setText(key.label());
                    setIcon(new Swatch(selected().color(key)));
                    setIconTextGap(8);
                    setBorder(BorderFactory.createEmptyBorder(2, 16, 2, 4));
                }
                default -> {
                }
            }
            return this;
        }
    }

    private value record Swatch(Color color) implements Icon {

        @Override
        public void paintIcon(Component component, Graphics g, int x, int y) {
            g.setColor(color);
            g.fillRect(x, y, getIconWidth(), getIconHeight());
            g.setColor(Theme.hint());
            g.drawRect(x, y, getIconWidth() - 1, getIconHeight() - 1);
        }

        @Override
        public int getIconWidth() {
            return 22;
        }

        @Override
        public int getIconHeight() {
            return 14;
        }
    }

    /**
     * A console's output and a diff's changes, drawn in the scheme in use.
     */
    private static final class OutputSample extends JComponent {

        private value record Line(String text, Key color, Key background, int strongFrom, int strongTo) {

            Line(String text, Key color) {
                this(text, color, null, 0, 0);
            }
        }

        private static final List<Line> LINES = List.of(
            new Line("java Greeter.java Ann", Key.CONSOLE_SYSTEM),
            new Line("Hello, Ann!!!", Key.TEXT),
            new Line("Exception in thread \"main\" java.lang.IllegalStateException: no names left", Key.CONSOLE_ERROR),
            new Line("\tat Greeter.greet(Greeter.java:16)", Key.CONSOLE_ERROR, Key.LINK, 18, 33),
            new Line("Bob", Key.CONSOLE_INPUT),
            new Line("        greet(name, TIMES);", Key.TEXT, Key.INSERTED, 8, 13),
            new Line("        System.out.println(name);", Key.TEXT, Key.DELETED, 8, 18),
            new Line("        for (var name : names) {", Key.TEXT, Key.MODIFIED, 24, 29),
            new Line("        return TIMES * 2;", Key.TEXT, Key.CONFLICT, 15, 24)
        );

        OutputSample() {
            Theme.followEditorFont(this);
            setPreferredSize(new Dimension(400, 230));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            var g = (Graphics2D) graphics;
            CodeEditor.applyTextHints(g);
            g.setColor(Theme.color(Key.BACKGROUND));
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setFont(getFont());
            var metrics = g.getFontMetrics();
            var lineHeight = Math.round(metrics.getHeight() * 1.25f);
            var y = 6;
            for (var line : LINES) {
                var text = line.text().replace("\t", "    ");
                var shift = text.length() - line.text().length();
                var baseline = y + metrics.getAscent() + ((lineHeight - metrics.getHeight()) / 2);
                var from = line.strongFrom() + ((line.strongFrom() > 0) ? shift : 0);
                var to = line.strongTo() + ((line.strongTo() > 0) ? shift : 0);
                var left = 8 + metrics.stringWidth(text.substring(0, Math.min(from, text.length())));
                var right = 8 + metrics.stringWidth(text.substring(0, Math.min(to, text.length())));
                if (line.background() == Key.LINK) {
                    g.setColor(Theme.color(line.color()));
                    g.drawString(text, 8, baseline);
                    var link = text.substring(Math.min(from, text.length()), Math.min(to, text.length()));
                    g.setColor(Theme.color(Key.BACKGROUND));
                    g.fillRect(left, y, right - left, lineHeight);
                    g.setColor(Theme.color(Key.LINK));
                    g.drawString(link, left, baseline);
                    g.fillRect(left, baseline + 2, right - left, 1);
                } else {
                    if (line.background() != null) {
                        var strong = Key.valueOf(line.background().name() + "_STRONG");
                        g.setColor(Theme.color(line.background()));
                        g.fillRect(0, y, getWidth(), lineHeight);
                        g.setColor(Theme.color(strong));
                        g.fillRect(left, y, right - left, lineHeight);
                    }
                    g.setColor(Theme.color(line.color()));
                    g.drawString(text, 8, baseline);
                }
                y += lineHeight;
            }
        }
    }

    /**
     * Files as the project tree and the git panel list them, each named in the colour of its status, on the background
     * of the window's look.
     */
    private static final class FileStatusSample extends JComponent {

        private value record Row(String name, String status, Key color) {
        }

        private static final List<Row> ROWS = List.of(
            new Row("Greeter.java", "modified", Key.FILE_MODIFIED),
            new Row("Names.java", "added", Key.FILE_ADDED),
            new Row("Old.java", "deleted", Key.FILE_DELETED),
            new Row("notes.txt", "untracked", Key.FILE_UNTRACKED),
            new Row("Merge.java", "conflicted", Key.FILE_CONFLICTED),
            new Row("build.log", "ignored", Key.FILE_IGNORED)
        );

        FileStatusSample() {
            setPreferredSize(new Dimension(210, 230));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            var g = (Graphics2D) graphics;
            CodeEditor.applyTextHints(g);
            var background = UIManager.getColor("Tree.background");
            g.setColor((background != null) ? background : getBackground());
            g.fillRect(0, 0, getWidth(), getHeight());
            var font = UIManager.getFont("Tree.font");
            g.setFont((font != null) ? font : getFont());
            var metrics = g.getFontMetrics();
            var lineHeight = Math.round(metrics.getHeight() * 1.5f);
            var y = 6 + metrics.getAscent();
            var statusColumn = 12 + metrics.stringWidth("Greeter.java") + 16;
            for (var row : ROWS) {
                g.setColor(Theme.color(row.color()));
                g.drawString(row.name(), 12, y);
                g.setColor(Theme.hint());
                g.drawString(row.status(), statusColumn, y);
                y += lineHeight;
            }
        }
    }

    private static final class SampleHost implements CodeEditor.Host {

        @Override
        public boolean canNavigate(CodeEditor editor, Pos pos) {
            return false;
        }

        @Override
        public void navigate(CodeEditor editor, Pos pos, Point point) {
        }

        @Override
        public void caretMoved(CodeEditor editor) {
        }

        @Override
        public void documentChanged(CodeEditor editor) {
        }
    }
}
