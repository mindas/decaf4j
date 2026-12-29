package decaf4j.views;

import decaf4j.analysis.Declaration;
import decaf4j.analysis.FileAnalysis;
import decaf4j.analysis.FileAnalysis.Inheritors;
import decaf4j.analysis.FileAnalysis.Member;
import decaf4j.models.DiskState;
import decaf4j.models.Document;
import decaf4j.navigation.Declarations;
import decaf4j.navigation.SourceFile;
import decaf4j.syntax.Highlighter;
import decaf4j.syntax.Language;
import decaf4j.testing.TestNode;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;

/**
 * One open file: its document, highlighter and editor, in a scroll pane with the gutter as row header, and above them
 * the bar that says the file changed on disk and the bar that finds and replaces text in it. It keeps the state the
 * file was in on disk when it was last read or saved, to notice when something else changes it. While javac analyses
 * the file, or looks for what implements it, a badge in the editor's top right corner says so, as IntelliJ IDEA's
 * "Analyzing…" does: on a large project it takes seconds before the problems and the gutter's arrows show.
 *
 * <p>An HTML or Markdown file's tab has a bar above the editor that switches it between its source and the page it
 * makes, as IntelliJ IDEA's "Editor Only" and "Preview Only" do: the page is drawn from the document's text, unsaved
 * edits included, and the editor, with its caret and undo, is only hidden while the page shows. The user's last choice
 * between the two, in any tab, is what every such tab shows when it is next chosen ({@link #previewPreferred}).
 */
public final class EditorTab extends JPanel implements SourceFile {

    private final Path path;
    private final Language language;
    private final Document document;
    private String name;
    private final CodeEditor editor;
    private final Gutter gutter;
    private final Highlighter highlighter;
    private final FindBar findBar;
    private final DiskBar diskBar = new DiskBar();

    /**
     * Where a bar of a tool's goes over the other bars, as the console bar over an SQL file.
     */
    private final JPanel toolBarSlot = new JPanel(new BorderLayout());

    /**
     * The editor, or for an HTML or Markdown file the editor and its page, one shown at a time.
     */
    private final JPanel views = new JPanel(new CardLayout());

    /**
     * The page an HTML or Markdown file makes, made when first shown; null before, and for other files.
     */
    private HtmlPreview preview;

    private boolean previewShown;

    /**
     * Whether HTML and Markdown files show their page rather than their source: the user's last choice, kept in the IDE
     * settings, for every window.
     */
    private static boolean previewPreferred;

    /**
     * What is told of the user choosing the editor (false) or the page (true).
     */
    private Consumer<Boolean> onChoice = _ -> {
    };
    private final JToggleButton editButton = new JToggleButton("Editor");
    private final JToggleButton previewButton = new JToggleButton("Preview");
    private DiskState diskState;
    private Declarations declarations;
    private int declarationsVersion = -1;

    /**
     * What javac last made of the file, for a Java file, and the version of the document it was for; null before.
     */
    private FileAnalysis analysis;
    private int analysisVersion = -1;

    /**
     * What extends, implements or overrides the file's types and methods, as last found, perhaps for an earlier text of
     * it: matched with the members of the latest analysis by their keys. Null before.
     */
    private Inheritors inheritors;

    private Map<String, TestNode.State> testStates = Map.of();

    /**
     * The most declarations an arrow's tooltip names.
     */
    private static final int TIP_NAMES = 5;

    private static final int BADGE_MARGIN = 8;

    /**
     * The corner badge showing the work javac is doing on the file.
     */
    private final ActivityIndicator badge = new ActivityIndicator();

    /**
     * The newest version of the text javac was asked to analyse and the newest it answered for; the analysis is due
     * while the first is newer.
     */
    private int analysisAsked = -1;

    private int analysisAnswered = -1;

    /**
     * The same for finding what extends, implements or overrides the file's types and methods.
     */
    private int inheritorsAsked = -1;

    private int inheritorsAnswered = -1;

    public EditorTab(Path path, Document document, CodeEditor.Host host) {
        super(new BorderLayout());
        this.path = path;
        this.document = document;
        language = Language.forFile(path);
        highlighter = new Highlighter(document, language);
        editor = new CodeEditor(document, highlighter, host);
        editor.setFoldable(true);
        gutter = new Gutter(editor);
        editor.setGutter(gutter);
        editor.setLineBackgrounds(this::lineBackground);
        var scrollPane = new JScrollPane(editor);
        scrollPane.setRowHeaderView(gutter);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        Theme.follow(this, () -> {
            scrollPane.getViewport().setBackground(Theme.color(Key.BACKGROUND));
            scrollPane.getRowHeader().setBackground(Theme.color(Key.BACKGROUND));
        });
        Theme.follow(badge, () -> badge.asBadge(Theme.color(Key.BACKGROUND), Theme.color(Key.GUTTER_SEPARATOR)));
        views.add(withBadge(scrollPane), EDITOR_CARD);
        add(views, BorderLayout.CENTER);
        findBar = new FindBar(editor, document);
        var bars = new JPanel(new BorderLayout());
        bars.add(diskBar, BorderLayout.NORTH);
        bars.add(findBar, BorderLayout.SOUTH);
        var toolBars = new JPanel(new BorderLayout());
        toolBars.add(toolBarSlot, BorderLayout.CENTER);
        if (hasPreview()) {
            toolBars.add(previewBar(), BorderLayout.NORTH);
            document.addListener((_, _, _) -> {
                if (previewShown) {
                    // Once for a burst of edits, such as a reload from disk.
                    SwingUtilities.invokeLater(this::refreshPreview);
                }
            });
        }
        var top = new JPanel(new BorderLayout());
        top.add(toolBars, BorderLayout.NORTH);
        top.add(bars, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
    }

    private static final String EDITOR_CARD = "editor";
    private static final String PREVIEW_CARD = "preview";

    /**
     * Whether a file is HTML, shown as it is in its tab's preview: an .html or .htm file.
     */
    static boolean isHtml(Path file) {
        var name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".html") || name.endsWith(".htm");
    }

    /**
     * Whether a file is Markdown, turned into HTML for its tab's preview: an .md or .markdown file.
     */
    static boolean isMarkdown(Path file) {
        var name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".md") || name.endsWith(".markdown");
    }

    /**
     * The bar with the Editor and Preview buttons, at the right, as IntelliJ IDEA has them over an editor with a preview.
     */
    private JPanel previewBar() {
        var bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 2));
        var group = new ButtonGroup();
        for (var button : List.of(editButton, previewButton)) {
            button.putClientProperty("JButton.buttonType", "toolBarButton");
            button.setFocusable(false);
            group.add(button);
            bar.add(button);
        }
        Keymap.tooltip(editButton, IdeAction.EDITOR_ONLY, "Edit the source", "");
        Keymap.tooltip(previewButton, IdeAction.PREVIEW_ONLY, "Show the page as a browser would", "");
        editButton.setSelected(true);
        editButton.addActionListener(_ -> choose(false));
        previewButton.addActionListener(_ -> choose(true));
        Theme.follow(bar, () -> bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.color(Key.GUTTER_SEPARATOR))));
        return bar;
    }

    /**
     * Whether the tab can show its file as a page.
     */
    boolean hasPreview() {
        return isHtml(path) || isMarkdown(path);
    }

    /**
     * Whether the tab shows its file as a page rather than its source.
     */
    boolean previewShown() {
        return previewShown;
    }

    static boolean previewPreferred() {
        return previewPreferred;
    }

    static void preferPreview(boolean preview) {
        previewPreferred = preview;
    }

    void onChoice(Consumer<Boolean> told) {
        onChoice = told;
    }

    /**
     * Shows the page or the editor as the user chose, and tells of the choice, for other tabs to follow it.
     */
    void choose(boolean preview) {
        if (!hasPreview()) {
            return;
        }
        showPreview(preview);
        onChoice.accept(preview);
    }

    /**
     * Shows the page the file's text makes, or the editor again; nothing for a file that has no preview.
     */
    void showPreview(boolean show) {
        if (!hasPreview() || ((show == previewShown) && (!show || (preview != null)))) {
            return;
        }
        previewShown = show;
        editButton.setSelected(!show);
        previewButton.setSelected(show);
        var cards = (CardLayout) views.getLayout();
        if (show) {
            if (preview == null) {
                preview = new HtmlPreview(path, isMarkdown(path));
                views.add(preview, PREVIEW_CARD);
            }
            refreshPreview();
            cards.show(views, PREVIEW_CARD);
            preview.panel().requestFocusInWindow();
        } else {
            cards.show(views, EDITOR_CARD);
            editor.requestFocusInWindow();
        }
    }

    private void refreshPreview() {
        if (previewShown) {
            preview.show(document.text());
        }
    }

    JToggleButton editButton() {
        return editButton;
    }

    JToggleButton previewButton() {
        return previewButton;
    }

    /**
     * The page the file makes, or null before it was first shown, for tests.
     */
    HtmlPreview preview() {
        return preview;
    }

    /**
     * The scroll pane with the badge over its top right corner, left of the scroll bar.
     */
    private JLayeredPane withBadge(JScrollPane scrollPane) {
        var layers = new JLayeredPane() {
            @Override
            public void doLayout() {
                scrollPane.setBounds(0, 0, getWidth(), getHeight());
                var size = badge.getPreferredSize();
                var bar = scrollPane.getVerticalScrollBar();
                var right = bar.isVisible() ? bar.getWidth() : 0;
                badge.setBounds(getWidth() - right - size.width - BADGE_MARGIN, BADGE_MARGIN, size.width, size.height);
            }
        };
        layers.add(scrollPane, JLayeredPane.DEFAULT_LAYER);
        layers.add(badge, JLayeredPane.PALETTE_LAYER);
        return layers;
    }

    /**
     * Puts a bar over the editor, above the disk and find bars, in place of any before it.
     */
    void setToolBar(JComponent bar) {
        toolBarSlot.removeAll();
        toolBarSlot.add(bar, BorderLayout.CENTER);
        toolBarSlot.revalidate();
    }

    /**
     * The bar over the editor, or null.
     */
    JComponent toolBar() {
        return (toolBarSlot.getComponentCount() == 0) ? null : (JComponent) toolBarSlot.getComponent(0);
    }

    @Override
    public Path path() {
        return path;
    }

    /**
     * javac was asked to analyse the text at {@code version}.
     */
    void analysisAsked(int version) {
        analysisAsked = Math.max(analysisAsked, version);
        updateBadge();
    }

    /**
     * javac answered for the text at {@code version}, with an analysis or a problem.
     */
    void analysisAnswered(int version) {
        analysisAnswered = Math.max(analysisAnswered, version);
        updateBadge();
    }

    /**
     * javac was asked to find what extends, implements or overrides the file's types and methods, at {@code version}.
     */
    void inheritorsAsked(int version) {
        inheritorsAsked = Math.max(inheritorsAsked, version);
        updateBadge();
    }

    /**
     * javac answered what extends, implements or overrides them, at {@code version}.
     */
    void inheritorsAnswered(int version) {
        inheritorsAnswered = Math.max(inheritorsAnswered, version);
        updateBadge();
    }

    private void updateBadge() {
        if (analysisAnswered < analysisAsked) {
            badge.setRunning(List.of("Analysing…"));
        } else if (inheritorsAnswered < inheritorsAsked) {
            badge.setRunning(List.of("Finding implementations…"));
        } else {
            badge.setRunning(List.of());
        }
    }

    /**
     * The work the corner badge names, shown or not yet, for tests.
     */
    List<String> backgroundWork() {
        return badge.running();
    }

    /**
     * Whether the corner badge shows, for tests.
     */
    boolean badgeShown() {
        return badge.isSpinning();
    }

    public Language language() {
        return language;
    }

    @Override
    public Document document() {
        return document;
    }

    @Override
    public Highlighter highlighter() {
        return highlighter;
    }

    public CodeEditor editor() {
        return editor;
    }

    Gutter gutter() {
        return gutter;
    }

    /**
     * The bar above the editor that finds and replaces text in the file.
     */
    FindBar findBar() {
        return findBar;
    }

    /**
     * The bar above the editor that says the file changed on disk.
     */
    DiskBar diskBar() {
        return diskBar;
    }

    /**
     * The state the file was in on disk when it was last read, saved or reloaded, or its change last kept over.
     */
    DiskState diskState() {
        return diskState;
    }

    void setDiskState(DiskState state) {
        diskState = state;
    }

    /**
     * Marks the lines with a breakpoint (counted from 1, with their conditions, empty for none) in the gutter, and gives
     * them a background.
     */
    void setBreakpoints(Map<Integer, String> conditions) {
        var fromZero = new HashMap<Integer, String>();
        for (var entry : conditions.entrySet()) {
            fromZero.put(entry.getKey() - 1, entry.getValue());
        }
        gutter.setBreakpoints(fromZero);
        editor.repaint();
    }

    /**
     * Marks the line a debugged program stopped at (counted from 1), or none with -1.
     */
    void setExecutionLine(int line) {
        gutter.setExecutionLine(line - 1);
        editor.repaint();
    }

    private Color lineBackground(int line) {
        if (line == gutter.executionLine()) {
            return Theme.color(Key.EXECUTION_LINE);
        }
        return gutter.breakpoints().contains(line) ? Theme.color(Key.BREAKPOINT_LINE) : null;
    }

    public String title() {
        var shown = (name == null) ? path.getFileName().toString() : name;
        return document.isModified() ? shown + " *" : shown;
    }

    /**
     * Names the tab other than by its file, as a class outline is named after its class file.
     */
    void showAs(String shownName) {
        name = shownName;
    }

    /**
     * The file's declarations, rescanned only after the document has changed.
     */
    @Override
    public Declarations declarations() {
        if ((declarations == null) || (declarationsVersion != document.version())) {
            declarations = Declarations.scan(document.lineCount(), document::line, highlighter::tokens, language);
            declarationsVersion = document.version();
        }
        return declarations;
    }

    /**
     * Keeps what javac made of the file at a version of its document, and underlines its problems.
     */
    void setAnalysis(FileAnalysis fileAnalysis, int version) {
        analysis = fileAnalysis;
        analysisVersion = version;
        var squiggles = new ArrayList<CodeEditor.Squiggle>();
        for (var problem : fileAnalysis.problems()) {
            var severity = severity(problem);
            if (severity != null) {
                squiggles.add(new CodeEditor.Squiggle(problem.start(), problem.end(), severity, problem.message()));
            }
        }
        editor.setSquiggles(squiggles);
        showInheritance();
        showRunMarks();
    }

    /**
     * Shows beside the file's tests how they last went: by class, and by class and method as
     * {@code TestResults.bySource} names them.
     */
    void setTestStates(Map<String, TestNode.State> states) {
        testStates = states;
        if (currentAnalysis() != null) {
            showRunMarks();
            return;
        }
        // The lines moved since the last analysis: the marks stay on theirs and change in place.
        var marks = new HashMap<Integer, Gutter.RunMark>();
        gutter.runMarks().forEach((line, mark) -> marks.put(line, new Gutter.RunMark(mark.point(), stateOf(mark.point()))));
        gutter.setRunMarks(marks);
    }

    private void showRunMarks() {
        var marks = new HashMap<Integer, Gutter.RunMark>();
        for (var point : analysis.runPoints()) {
            marks.put(point.name().line(), new Gutter.RunMark(point, stateOf(point)));
        }
        gutter.setRunMarks(marks);
    }

    private TestNode.State stateOf(FileAnalysis.RunPoint point) {
        return testStates.get((point.method() == null) ? point.className() : point.className() + "#" + point.method());
    }

    /**
     * Forgets what javac made of the file, taking its underlines and gutter arrows away, as when Java analysis is turned
     * off.
     */
    void clearAnalysis() {
        analysis = null;
        analysisVersion = -1;
        inheritors = null;
        editor.setSquiggles(List.of());
        gutter.setInheritance(Map.of());
        gutter.setRunMarks(Map.of());
    }

    /**
     * How a problem is underlined, or null for a hint, which only Alt+Enter and the light bulb offer.
     */
    static CodeEditor.Severity severity(FileAnalysis.Problem problem) {
        if (problem.error()) {
            return CodeEditor.Severity.ERROR;
        }
        if (problem.inspection() == null) {
            return CodeEditor.Severity.WARNING;
        }
        return switch (problem.inspection().level()) {
            case WARNING -> CodeEditor.Severity.WARNING;
            case WEAK -> CodeEditor.Severity.WEAK;
            case HINT -> null;
        };
    }

    /**
     * Keeps what extends, implements or overrides the file's types and methods, and shows it in the gutter.
     */
    void setInheritors(Inheritors found) {
        inheritors = found;
        // An analysis of an earlier text puts arrows on the lines that text had; the next analysis shows them.
        if (currentAnalysis() != null) {
            showInheritance();
        }
    }

    /**
     * What extends, implements or overrides the file's types and methods, as last found, or null.
     */
    Inheritors inheritors() {
        return inheritors;
    }

    /**
     * The member of the latest analysis that {@code key} names, or null.
     */
    Member member(String key) {
        if (analysis == null) {
            return null;
        }
        for (var member : analysis.members()) {
            if (member.key().equals(key)) {
                return member;
            }
        }
        return null;
    }

    /**
     * Puts the arrows in the gutter: down beside a type or method that is extended, implemented or overridden, up beside
     * a method that implements or overrides another.
     */
    private void showInheritance() {
        var lines = new HashMap<Integer, Gutter.Inheritance>();
        for (var member : analysis.members()) {
            var below = (inheritors == null) ? List.<Declaration.InSource>of() : inheritors.of(member.key());
            var implemented = below.isEmpty() ? null : implementedHow(member) + names(below);
            String implementing = null;
            if ((member.kind() == Member.Kind.METHOD) && !member.supers().isEmpty()) {
                implementing = (member.implementsOnly() ? "Implements " : "Overrides ") + names(member.supers());
            }
            if ((implemented != null) || (implementing != null)) {
                lines.put(member.name().line(), new Gutter.Inheritance(member.key(), implemented, implementing));
            }
        }
        gutter.setInheritance(lines);
    }

    private static String implementedHow(Member member) {
        if (member.kind() == Member.Kind.TYPE) {
            return member.isAbstract() ? "Implemented by " : "Subclassed by ";
        }
        return member.isAbstract() ? "Implemented in " : "Overridden in ";
    }

    private static String names(List<? extends Declaration> declarations) {
        var shown = declarations.stream().limit(TIP_NAMES).map(Declaration::description).toList();
        var more = declarations.size() - shown.size();
        return String.join(", ", shown) + ((more > 0) ? " and " + more + " more" : "");
    }

    /**
     * What javac made of the file as it is now, or null when it has not analysed it since it last changed.
     */
    public FileAnalysis currentAnalysis() {
        return (analysisVersion == document.version()) ? analysis : null;
    }

    /**
     * What javac last made of the file, perhaps before its latest edits, or null.
     */
    FileAnalysis lastAnalysis() {
        return analysis;
    }

    /**
     * Saves the file, and remembers the state it is in on disk afterwards.
     */
    public void save() throws IOException {
        var bytes = document.save(path);
        diskState = DiskState.written(path, bytes);
        diskBar.clear();
    }
}
