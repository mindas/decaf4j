package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.analysis.FileAnalysis.RunPoint;
import decaf4j.git.BlameLine;
import decaf4j.models.Document;
import decaf4j.testing.TestNode;
import decaf4j.views.ColorScheme.Key;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;

/**
 * Line numbers beside the editor, shown as the scroll pane's row header so they scroll with it. When the file is
 * annotated with git blame, a column before the numbers shows who last changed each line and when, brighter the more
 * recent the change; hovering shows the commit and marks all its lines, and a click opens it. A line edited since the
 * annotation was made shows nothing until the file is annotated again.
 *
 * <p>A column after the numbers shows the breakpoints, as red dots (with a question mark when they have a condition),
 * and an arrow where a debugged program stopped; clicking a line's number or that column adds or removes its
 * breakpoint, and the menu edits its condition.
 *
 * <p>A column after that, in a file with something to run, has a run icon beside its {@code main} method and its tests,
 * which shows how a test last went; clicking it offers to run or debug it.
 *
 * <p>In a Java file, a column after that shows where a type or method is implemented or overridden, with an arrow
 * pointing down, and where a method implements or overrides another, with one pointing up; clicking an arrow goes there.
 *
 * <p>In an editor that folds, a last column shows an arrow beside each line that starts a block: pointing down while the
 * block is shown, right while it is folded; clicking it folds or unfolds the block. The gutter shows the lines shown,
 * row by row, as the editor does.
 */
public final class Gutter extends JComponent {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    private static final int MIN_DIGITS = 3;
    private static final int AUTHOR_CHARS = 14;
    private static final int ANNOTATION_CHARS = "2024-01-31".length() + 1 + AUTHOR_CHARS + 2;
    private static final int MARKER_CHARS = 2;
    private static final int INHERITANCE_CHARS = 2;
    private static final int FOLD_CHARS = 2;
    private static final int RUN_CHARS = 2;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    /**
     * What a line's inheritance arrows say, as their tooltips, about the type or method it declares, which {@code key}
     * names as {@code FileAnalysis.Member} does: what extends, implements or overrides it ({@code implemented}), and
     * what it implements or overrides ({@code implementing}); null for no arrow.
     */
    value record Inheritance(String key, String implemented, String implementing) {
    }

    /**
     * What a click on an inheritance arrow does.
     */
    interface InheritanceClick {

        /**
         * A line's arrow was clicked: the one pointing up when {@code up}; {@code point} is where, in the gutter.
         */
        void clicked(Inheritance arrows, boolean up, Point point);
    }

    /**
     * What a line's run icon runs, and how that last went when it is a test, or null.
     */
    value record RunMark(RunPoint point, TestNode.State state) {

        private Icon icon() {
            return switch (state) {
                case PASSED -> Icons.RUN_PASSED;
                case FAILED -> Icons.RUN_FAILED;
                case null, default -> Icons.RUN;
            };
        }

        private String tip() {
            var what = (point.kind() == RunPoint.Kind.MAIN) ? "Run the program" : "Run the test";
            return switch (state) {
                case PASSED -> what + ": it passed";
                case FAILED -> what + ": it failed";
                case null, default -> what;
            };
        }
    }

    /**
     * What a click on a run icon does.
     */
    interface RunClick {
        void clicked(RunMark mark, Point point);
    }

    private final CodeEditor editor;

    /**
     * Its listener on the editor's document, kept to be removed again.
     */
    private final Document.Listener documentListener = this::linesChanged;
    private Runnable blameToggle;
    private Consumer<BlameLine> commitOpener;
    private IntConsumer breakpointToggle;
    private IntConsumer breakpointEditor;

    /**
     * What a click on an inheritance arrow does; null when the gutter has no column for them, as outside Java files.
     */
    private InheritanceClick inheritanceClick;

    /**
     * The lines with inheritance arrows, counted from 0.
     */
    private Map<Integer, Inheritance> inheritance = Map.of();

    private RunClick runClick;

    /**
     * The lines with a run icon, counted from 0.
     */
    private Map<Integer, RunMark> runMarks = Map.of();

    /**
     * The lines with a breakpoint, counted from 0, and their conditions; an empty one for a breakpoint that always stops.
     */
    private Map<Integer, String> breakpoints = Map.of();
    private int executionLine = -1;

    /**
     * Who last changed each line, by line; null when the file is not annotated. An entry is null for a line edited
     * since.
     */
    private List<BlameLine> blame;
    private long oldest;
    private long newest;
    private String hoveredCommit;

    Gutter(CodeEditor editor) {
        this.editor = editor;
        setOpaque(true);
        setFont(editor.getFont());
        editor.document().addListener(documentListener);
        var mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                showMenu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                showMenu(event);
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                if (!SwingUtilities.isLeftMouseButton(event)) {
                    return;
                }
                var line = annotationAt(event.getX(), event.getY());
                var number = editor.shownLineAtY(event.getY());
                if ((line != null) && (commitOpener != null)) {
                    commitOpener.accept(line);
                } else if (event.getX() >= foldLeft()) {
                    if ((number >= 0) && (editor.folds().end(number) >= 0)) {
                        editor.toggleFold(number);
                    }
                } else if ((event.getX() >= runLeft()) && (event.getX() < inheritanceLeft())) {
                    if (runMarks.containsKey(number)) {
                        runClick.clicked(runMarks.get(number), event.getPoint());
                    }
                } else if (event.getX() >= inheritanceLeft()) {
                    var up = inheritanceArrowAt(number, event.getX());
                    if (up != null) {
                        inheritanceClick.clicked(inheritance.get(number), up, event.getPoint());
                    } else if (showsBulb(number)) {
                        editor.showContextActions();
                    }
                } else if ((event.getX() >= annotationWidth()) && (breakpointToggle != null) && (number >= 0)) {
                    breakpointToggle.accept(number);
                }
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                var line = annotationAt(event.getX(), event.getY());
                var onArrow = (event.getX() >= inheritanceLeft()) && (event.getX() < foldLeft()) &&
                    (inheritanceArrowAt(editor.shownLineAtY(event.getY()), event.getX()) != null);
                var onRun = (event.getX() >= runLeft()) && (event.getX() < inheritanceLeft()) &&
                    runMarks.containsKey(editor.shownLineAtY(event.getY()));
                var hand = (line != null) || onArrow || onRun;
                setCursor(Cursor.getPredefinedCursor(hand ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                hover((line == null) ? null : line.commit());
            }

            @Override
            public void mouseExited(MouseEvent event) {
                hover(null);
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    /**
     * Stops following the document, for a gutter that goes away while its document stays.
     */
    void detach() {
        editor.document().removeListener(documentListener);
    }

    /**
     * What the gutter's menu runs to annotate the file with git blame, or to close the annotations.
     */
    void onToggleBlame(Runnable toggle) {
        blameToggle = toggle;
    }

    /**
     * What a click on a line's number does: add or remove its breakpoint (the line counted from 0).
     */
    void onToggleBreakpoint(IntConsumer toggle) {
        breakpointToggle = toggle;
    }

    /**
     * What the menu's Edit Breakpoint does for a line (counted from 0): edit its condition, adding a breakpoint when the
     * line has none.
     */
    void onEditBreakpoint(IntConsumer editor) {
        breakpointEditor = editor;
    }

    /**
     * The lines with a breakpoint, counted from 0, and their conditions (empty for none).
     */
    void setBreakpoints(Map<Integer, String> conditions) {
        if (!conditions.equals(breakpoints)) {
            breakpoints = Map.copyOf(conditions);
            repaint();
        }
    }

    Set<Integer> breakpoints() {
        return breakpoints.keySet();
    }

    /**
     * The condition of a line's breakpoint (counted from 0): empty when it has none, null when there is no breakpoint.
     */
    String condition(int line) {
        return breakpoints.get(line);
    }

    /**
     * The line a debugged program stopped at, counted from 0, or -1.
     */
    void setExecutionLine(int line) {
        if (line != executionLine) {
            executionLine = line;
            repaint();
        }
    }

    int executionLine() {
        return executionLine;
    }

    /**
     * Gives the gutter a column for inheritance arrows, which {@code click} handles; null takes it away.
     */
    void onInheritanceClick(InheritanceClick click) {
        inheritanceClick = click;
        if (click != null) {
            ToolTipManager.sharedInstance().registerComponent(this);
        } else if (blame == null) {
            ToolTipManager.sharedInstance().unregisterComponent(this);
        }
        revalidate();
        repaint();
    }

    /**
     * The lines with inheritance arrows, counted from 0.
     */
    void setInheritance(Map<Integer, Inheritance> lines) {
        if (!lines.equals(inheritance)) {
            inheritance = Map.copyOf(lines);
            repaint();
        }
    }

    Map<Integer, Inheritance> inheritance() {
        return inheritance;
    }

    /**
     * What a click on a run icon does.
     */
    void onRunClick(RunClick click) {
        runClick = click;
    }

    /**
     * The lines with a run icon, counted from 0; the column shows when there are any.
     */
    void setRunMarks(Map<Integer, RunMark> marks) {
        if (marks.equals(runMarks)) {
            return;
        }
        var wider = marks.isEmpty() != runMarks.isEmpty();
        runMarks = Map.copyOf(marks);
        if (wider) {
            revalidate();
        }
        repaint();
    }

    Map<Integer, RunMark> runMarks() {
        return runMarks;
    }

    /**
     * Shows who last changed each line; {@code opener} opens a line's commit when its annotation is clicked.
     */
    void setBlame(List<BlameLine> lines, Consumer<BlameLine> opener) {
        blame = new ArrayList<>(lines);
        commitOpener = opener;
        oldest = Long.MAX_VALUE;
        newest = Long.MIN_VALUE;
        for (var line : lines) {
            if (line.committed()) {
                oldest = Math.min(oldest, line.time().getEpochSecond());
                newest = Math.max(newest, line.time().getEpochSecond());
            }
        }
        ToolTipManager.sharedInstance().registerComponent(this);
        revalidate();
        repaint();
    }

    void clearBlame() {
        blame = null;
        hoveredCommit = null;
        if (inheritanceClick == null) {
            ToolTipManager.sharedInstance().unregisterComponent(this);
        }
        revalidate();
        repaint();
    }

    boolean hasBlame() {
        return blame != null;
    }

    /**
     * Who last changed a line, or null when the file is not annotated, the line is not committed, or it was edited
     * since.
     */
    BlameLine blameAt(int line) {
        if ((blame == null) || (line < 0) || (line >= blame.size())) {
            return null;
        }
        var entry = blame.get(line);
        return ((entry != null) && entry.committed()) ? entry : null;
    }

    /**
     * The annotation a line shows: its date and author, or an empty text.
     */
    String annotation(int line) {
        var entry = blameAt(line);
        return (entry == null) ? "" : DATE.format(entry.time()) + " " + shortAuthor(entry.author());
    }

    @Override
    public String getToolTipText(MouseEvent event) {
        var line = annotationAt(event.getX(), event.getY());
        if (line == null) {
            var shown = editor.shownLineAtY(event.getY());
            if ((event.getX() >= inheritanceLeft()) && (event.getX() < foldLeft())) {
                return inheritanceTip(shown, event.getX());
            }
            if ((event.getX() >= runLeft()) && (event.getX() < inheritanceLeft())) {
                var mark = runMarks.get(shown);
                return (mark == null) ? null : mark.tip();
            }
            var onMarkers = (event.getX() >= annotationWidth()) && (event.getX() < runLeft());
            var condition = onMarkers ? breakpoints.get(shown) : null;
            if (condition == null) {
                return null;
            }
            var when = condition.isEmpty() ? "" : "<br>Stops when <b>" + HTML.escape(condition) + "</b>";
            return "<html>Breakpoint" + when + "<br><i>Click to remove; the menu edits the condition</i></html>";
        }
        return "<html><b>" + line.shortId() + "</b> " + HTML.escape(line.author()) + " &lt;" + HTML.escape(line.email()) + "&gt;<br>" +
            DATE_TIME.format(line.time()) + "<br><br>" + HTML.escape(line.summary()) + "<br><br><i>Click to show the commit</i></html>";
    }

    @Override
    public Dimension getPreferredSize() {
        var digits = Math.max(MIN_DIGITS, Integer.toString(editor.document().lineCount()).length());
        var chars = digits + 3 + MARKER_CHARS + (editor.isFoldable() ? FOLD_CHARS : 0) + ((blame == null) ? 0 : ANNOTATION_CHARS) +
            ((inheritanceClick == null) ? 0 : INHERITANCE_CHARS) + (runMarks.isEmpty() ? 0 : RUN_CHARS);
        return new Dimension(Math.round(chars * editor.advance()), editor.getPreferredSize().height);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        var g = (Graphics2D) graphics;
        CodeEditor.applyTextHints(g);
        var clip = g.getClipBounds();
        g.setColor(Theme.color(Key.BACKGROUND));
        g.fillRect(clip.x, clip.y, clip.width, clip.height);
        g.setFont(getFont());
        var lineHeight = editor.lineHeight();
        var advance = editor.advance();
        var folds = editor.folds();
        var firstRow = Math.max(0, clip.y / lineHeight);
        var lastRow = Math.min(folds.rowCount() - 1, (clip.y + clip.height) / lineHeight);
        var markerWidth = Math.round(MARKER_CHARS * advance);
        var foldLeft = foldLeft();
        var inheritanceLeft = inheritanceLeft();
        var runLeft = runLeft();
        var right = runLeft - markerWidth - (0.5f * advance);
        var caretLine = editor.caret().line();
        var annotationWidth = annotationWidth();
        var lineCount = editor.document().lineCount();
        var line = folds.lineAtRow(firstRow);
        for (var row = firstRow; (row <= lastRow) && (line < lineCount); row++, line = folds.nextShown(line)) {
            var top = row * lineHeight;
            var baseline = top + editor.baselineOffset();
            var entry = blameAt(line);
            if (entry != null) {
                if (entry.commit().equals(hoveredCommit)) {
                    g.setColor(Theme.color(Key.CURRENT_LINE));
                    g.fillRect(0, top, annotationWidth, lineHeight);
                }
                g.setColor(ageColor(entry));
                g.drawString(annotation(line), 0.5f * advance, baseline);
            }
            var number = Integer.toString(line + 1);
            g.setColor((line == caretLine) ? Theme.color(Key.CURRENT_LINE_NUMBER) : Theme.color(Key.LINE_NUMBER));
            g.drawString(number, right - (number.length() * advance), baseline);
            paintMarkers(g, line, top, runLeft - markerWidth - 1, markerWidth, lineHeight);
            var mark = runMarks.get(line);
            if (mark != null) {
                var icon = mark.icon();
                var x = runLeft + ((inheritanceLeft - runLeft - icon.getIconWidth()) / 2);
                icon.paintIcon(this, g, x, top + ((lineHeight - icon.getIconHeight()) / 2));
            }
            var arrows = inheritance.get(line);
            if (arrows != null) {
                paintInheritance(g, arrows, inheritanceLeft, top, foldLeft - inheritanceLeft, lineHeight);
            } else if (showsBulb(line)) {
                var bulb = editor.bulb();
                var x = inheritanceLeft + ((foldLeft - inheritanceLeft - bulb.getIconWidth()) / 2);
                bulb.paintIcon(this, g, x, top + ((lineHeight - bulb.getIconHeight()) / 2));
            }
            if (editor.isFoldable() && (folds.end(line) >= 0)) {
                paintFoldArrow(g, folds.isFolded(line), foldLeft, top, getWidth() - foldLeft, lineHeight);
            }
        }
        if (blame != null) {
            g.setColor(Theme.color(Key.GUTTER_SEPARATOR));
            g.drawLine(annotationWidth, clip.y, annotationWidth, clip.y + clip.height);
        }
        g.setColor(Theme.color(Key.GUTTER_SEPARATOR));
        g.drawLine(getWidth() - 1, clip.y, getWidth() - 1, clip.y + clip.height);
    }

    /**
     * Whether the editor's light bulb is on {@code line} and shown here, in the inheritance column, as the line's indent
     * has no room for it and the line has no inheritance arrows.
     */
    private boolean showsBulb(int line) {
        return (inheritanceClick != null) &&
            (line == editor.caret().line()) &&
            (editor.bulb() != null) &&
            !inheritance.containsKey(line) &&
            (editor.bulbBounds() == null);
    }

    /**
     * Where the fold arrows' column starts: the gutter's right edge when the editor does not fold.
     */
    private int foldLeft() {
        return getWidth() - (editor.isFoldable() ? Math.round(FOLD_CHARS * editor.advance()) : 0);
    }

    /**
     * Where the inheritance arrows' column starts: where the fold arrows' does when there is none.
     */
    int inheritanceLeft() {
        return foldLeft() - ((inheritanceClick == null) ? 0 : Math.round(INHERITANCE_CHARS * editor.advance()));
    }

    /**
     * Where the run icons' column starts: where the inheritance arrows' does when there is none.
     */
    int runLeft() {
        return inheritanceLeft() - (runMarks.isEmpty() ? 0 : Math.round(RUN_CHARS * editor.advance()));
    }

    /**
     * Which of a line's inheritance arrows is at {@code x}: true for the one pointing up, false for the one pointing
     * down, null for none. When a line has both, the one pointing up is on the left.
     */
    private Boolean inheritanceArrowAt(int line, int x) {
        var arrows = (line < 0) ? null : inheritance.get(line);
        if ((arrows == null) || (inheritanceClick == null)) {
            return null;
        }
        if ((arrows.implemented() != null) && (arrows.implementing() != null)) {
            var middle = (inheritanceLeft() + foldLeft()) / 2;
            return x < middle;
        }
        return arrows.implementing() != null;
    }

    private String inheritanceTip(int line, int x) {
        var up = inheritanceArrowAt(line, x);
        if (up == null) {
            return null;
        }
        var arrows = inheritance.get(line);
        var text = up ? arrows.implementing() : arrows.implemented();
        return "<html>" + HTML.escape(text) + "<br><i>Click to go there</i></html>";
    }

    /**
     * A line's arrows: pointing up for what it implements or overrides, down for what implements or overrides it; side
     * by side when it has both.
     */
    private void paintInheritance(Graphics2D g, Inheritance arrows, int left, int top, int width, int height) {
        var both = (arrows.implemented() != null) && (arrows.implementing() != null);
        var slot = both ? (width / 2) : width;
        if (arrows.implementing() != null) {
            paintArrow(g, true, left, top, slot, height);
        }
        if (arrows.implemented() != null) {
            paintArrow(g, false, both ? left + slot : left, top, slot, height);
        }
    }

    /**
     * An arrow, pointing up or down, centred in a box.
     */
    private void paintArrow(Graphics2D g, boolean up, int left, int top, int width, int height) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var size = Math.max(6f, Math.min(width + 2, height) * 0.6f);
        var x = left + ((width - size) / 2f);
        var y = top + ((height - size) / 2f);
        var head = size * 0.5f;
        var stem = size * 0.18f;
        var middle = x + (size / 2f);
        var arrow = new Path2D.Float();
        if (up) {
            arrow.moveTo(middle, y);
            arrow.lineTo(x + size, y + head);
            arrow.lineTo(middle + stem, y + head);
            arrow.lineTo(middle + stem, y + size);
            arrow.lineTo(middle - stem, y + size);
            arrow.lineTo(middle - stem, y + head);
            arrow.lineTo(x, y + head);
        } else {
            arrow.moveTo(middle, y + size);
            arrow.lineTo(x + size, y + size - head);
            arrow.lineTo(middle + stem, y + size - head);
            arrow.lineTo(middle + stem, y);
            arrow.lineTo(middle - stem, y);
            arrow.lineTo(middle - stem, y + size - head);
            arrow.lineTo(x, y + size - head);
        }
        arrow.closePath();
        g.setColor(Theme.color(up ? Key.IMPLEMENTING : Key.IMPLEMENTED));
        g.fill(arrow);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_DEFAULT);
    }

    /**
     * A small triangle: pointing right for a folded block, down for one shown.
     */
    private void paintFoldArrow(Graphics2D g, boolean folded, int left, int top, int width, int height) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var size = Math.max(5f, Math.min(width, height) * 0.45f);
        var x = left + ((width - size) / 2f);
        var y = top + ((height - size) / 2f);
        var arrow = new Path2D.Float();
        if (folded) {
            arrow.moveTo(x + (size * 0.2f), y);
            arrow.lineTo(x + (size * 0.9f), y + (size / 2f));
            arrow.lineTo(x + (size * 0.2f), y + size);
        } else {
            arrow.moveTo(x, y + (size * 0.2f));
            arrow.lineTo(x + size, y + (size * 0.2f));
            arrow.lineTo(x + (size / 2f), y + (size * 0.9f));
        }
        arrow.closePath();
        g.setColor(Theme.color(Key.LINE_NUMBER));
        g.fill(arrow);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_DEFAULT);
    }

    /**
     * The breakpoint's dot and the arrow of where the program stopped, centred in the marker column.
     */
    private void paintMarkers(Graphics2D g, int line, int top, int left, int width, int height) {
        var condition = breakpoints.get(line);
        var hasBreakpoint = condition != null;
        var stopped = line == executionLine;
        if (!hasBreakpoint && !stopped) {
            return;
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var size = Math.max(6, Math.min(width, height) - 6);
        var x = left + ((width - size) / 2);
        var y = top + ((height - size) / 2);
        if (hasBreakpoint) {
            g.setColor(Theme.color(Key.BREAKPOINT));
            g.fillOval(x, y, size, size);
            if (!condition.isEmpty() && !stopped) {
                var font = getFont().deriveFont(Font.BOLD, size * 0.95f);
                var metrics = g.getFontMetrics(font);
                g.setFont(font);
                g.setColor(Theme.color(Key.BACKGROUND));
                var textX = x + ((size - metrics.stringWidth("?")) / 2f);
                var textY = y + ((size + metrics.getAscent() - metrics.getDescent()) / 2f);
                g.drawString("?", textX, textY);
                g.setFont(getFont());
            }
        }
        if (stopped) {
            var arrow = new Path2D.Float();
            arrow.moveTo(x, y + (size * 0.25f));
            arrow.lineTo(x + (size * 0.5f), y + (size * 0.25f));
            arrow.lineTo(x + (size * 0.5f), y);
            arrow.lineTo(x + size, y + (size * 0.5f));
            arrow.lineTo(x + (size * 0.5f), y + size);
            arrow.lineTo(x + (size * 0.5f), y + (size * 0.75f));
            arrow.lineTo(x, y + (size * 0.75f));
            arrow.closePath();
            g.setColor(Theme.color(Key.EXECUTION_ARROW));
            g.fill(arrow);
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_DEFAULT);
    }

    /**
     * Keeps the annotations and inheritance arrows on their lines as the text changes: the lines replaced lose their
     * annotations, and those removed their arrows.
     */
    private void linesChanged(int firstLine, int removedLines, int insertedLines) {
        if (removedLines != insertedLines) {
            inheritance = moved(inheritance, firstLine, removedLines, insertedLines);
            runMarks = moved(runMarks, firstLine, removedLines, insertedLines);
            repaint();
        }
        if ((blame == null) || (firstLine > blame.size())) {
            return;
        }
        blame.subList(firstLine, Math.min(firstLine + removedLines, blame.size())).clear();
        blame.addAll(firstLine, Collections.nCopies(insertedLines, null));
        repaint();
    }

    /**
     * What lines have, moved with them: a line edited stays where it is, and only the lines removed beyond those put back
     * lose what they have.
     */
    private static <T> Map<Integer, T> moved(Map<Integer, T> lines, int firstLine, int removedLines, int insertedLines) {
        var kept = firstLine + Math.min(removedLines, insertedLines);
        var moved = new HashMap<Integer, T>();
        for (var entry : lines.entrySet()) {
            var line = entry.getKey();
            if (line < kept) {
                moved.put(line, entry.getValue());
            } else if (line >= firstLine + removedLines) {
                moved.put(line - removedLines + insertedLines, entry.getValue());
            }
        }
        return Map.copyOf(moved);
    }

    private void showMenu(MouseEvent event) {
        if (!event.isPopupTrigger() || ((blameToggle == null) && (breakpointToggle == null))) {
            return;
        }
        var menu = new JPopupMenu();
        var line = editor.shownLineAtY(event.getY());
        if ((breakpointToggle != null) && (line >= 0)) {
            var label = breakpoints.containsKey(line) ? "Remove Breakpoint" : "Add Breakpoint";
            var item = new JMenuItem(label + " (Line " + (line + 1) + ")");
            item.addActionListener(_ -> breakpointToggle.accept(line));
            menu.add(item);
            if (breakpointEditor != null) {
                var edit = new JMenuItem(breakpoints.containsKey(line) ? "Edit Breakpoint Condition…" : "Add Conditional Breakpoint…");
                edit.addActionListener(_ -> breakpointEditor.accept(line));
                menu.add(edit);
            }
        }
        if (blameToggle != null) {
            var item = new JMenuItem((blame == null) ? "Annotate with Git Blame" : "Close Annotations");
            item.addActionListener(_ -> blameToggle.run());
            menu.add(item);
        }
        menu.show(this, event.getX(), event.getY());
    }

    private void hover(String commit) {
        if ((commit == null) ? (hoveredCommit != null) : !commit.equals(hoveredCommit)) {
            hoveredCommit = commit;
            repaint();
        }
    }

    private BlameLine annotationAt(int x, int y) {
        if ((blame == null) || (x >= annotationWidth())) {
            return null;
        }
        return blameAt(editor.shownLineAtY(y));
    }

    private int annotationWidth() {
        return (blame == null) ? 0 : Math.round(ANNOTATION_CHARS * editor.advance());
    }

    /**
     * Brighter the more recent the change, from the oldest line in the file to the newest.
     */
    private Color ageColor(BlameLine line) {
        var span = newest - oldest;
        var age = (span <= 0) ? 1.0 : (line.time().getEpochSecond() - oldest) / (double) span;
        return blend(Theme.color(Key.BLAME_OLD), Theme.color(Key.BLAME_NEW), age);
    }

    private static Color blend(Color from, Color to, double amount) {
        var red = from.getRed() + ((to.getRed() - from.getRed()) * amount);
        var green = from.getGreen() + ((to.getGreen() - from.getGreen()) * amount);
        var blue = from.getBlue() + ((to.getBlue() - from.getBlue()) * amount);
        return new Color((int) Math.round(red), (int) Math.round(green), (int) Math.round(blue));
    }

    /**
     * An author's name cut to fit the column: whole when it fits, else the first name and the last name's initial,
     * else cut short with an ellipsis.
     */
    static String shortAuthor(String name) {
        var trimmed = name.strip();
        if (trimmed.length() <= AUTHOR_CHARS) {
            return trimmed;
        }
        var parts = trimmed.split("\\s+");
        if (parts.length > 1) {
            var initial = parts[0] + " " + parts[parts.length - 1].charAt(0) + ".";
            if (initial.length() <= AUTHOR_CHARS) {
                return initial;
            }
        }
        return trimmed.substring(0, AUTHOR_CHARS - 1) + "…";
    }
}
