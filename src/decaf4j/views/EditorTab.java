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
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

/**
 * One open file: its document, highlighter and editor, in a scroll pane with the gutter as row header, and above them
 * the bar that says the file changed on disk and the bar that finds and replaces text in it. It keeps the state the
 * file was in on disk when it was last read or saved, to notice when something else changes it. While javac analyses
 * the file, or looks for what implements it, a badge in the editor's top right corner says so, as IntelliJ IDEA's
 * "Analyzing…" does: on a large project it takes seconds before the problems and the gutter's arrows show.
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
        add(withBadge(scrollPane), BorderLayout.CENTER);
        findBar = new FindBar(editor, document);
        var bars = new JPanel(new BorderLayout());
        bars.add(diskBar, BorderLayout.NORTH);
        bars.add(findBar, BorderLayout.SOUTH);
        var top = new JPanel(new BorderLayout());
        top.add(toolBarSlot, BorderLayout.NORTH);
        top.add(bars, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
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
