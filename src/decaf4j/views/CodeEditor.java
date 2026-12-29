package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.analysis.CallSite;
import decaf4j.analysis.Documentation;
import decaf4j.analysis.ParameterInfo;
import decaf4j.models.Document;
import decaf4j.models.Folds;
import decaf4j.models.LineComments;
import decaf4j.models.LiveTemplate;
import decaf4j.models.Pos;
import decaf4j.models.Selection;
import decaf4j.syntax.Brackets;
import decaf4j.syntax.Highlighter;
import decaf4j.syntax.Language;
import decaf4j.views.ColorScheme.Key;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Graphics;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.font.FontRenderContext;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * The code editor: a custom-painted component that draws only the lines inside the clip, one run of text per stretch
 * of same-coloured tokens. Text sits on a monospaced grid. Painting goes through Java2D, so with
 * {@code -Dsun.java2d.opengl=true} it runs on the GPU.
 */
public final class CodeEditor extends JComponent implements Scrollable, Document.Listener {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * What the editor asks of the window around it.
     */
    public interface Host {
        boolean canNavigate(CodeEditor editor, Pos pos);

        void navigate(CodeEditor editor, Pos pos, Point point);

        void caretMoved(CodeEditor editor);

        void documentChanged(CodeEditor editor);

        /**
         * Says something in the status bar, such as why a command did nothing; an editor outside the main window says
         * nothing.
         */
        default void showMessage(String text) {
        }

        /**
         * Asks for code completion at the caret: {@code explicit} when the user asked (the completion key), not when
         * typing a dot did; the answer comes back through {@link CodeEditor#showCompletions}.
         */
        default void complete(CodeEditor editor, boolean explicit) {
        }

        /**
         * Shows the editor's context menu at a point in it, for the caret's position: asked by a right-click (or
         * Ctrl+click on a Mac), which first puts the caret where it clicked, or by the context menu key. An editor
         * outside the main window has none.
         */
        default void showContextMenu(CodeEditor editor, Point point) {
        }

        /**
         * Shows what can be done about the problems at the caret (Alt+Enter): their fixes, and turning their
         * inspections off. An editor outside the main window has none.
         */
        default void showContextActions(CodeEditor editor) {
        }

        /**
         * Asks what the call around the caret takes: {@code explicit} when the user asked, by its key, not when typing did;
         * the answer comes back through {@link CodeEditor#showParameters}.
         */
        default void parameterInfo(CodeEditor editor, boolean explicit) {
        }

        /**
         * Asks for the documentation of the name at a position, or of the call there: {@code hover} when the mouse rests
         * on it rather than the user asking by its key; the answer comes back through
         * {@link CodeEditor#showDocumentation}.
         */
        default void documentation(CodeEditor editor, Pos pos, boolean hover) {
        }

        /**
         * Gets the documentation of what a key names; {@code done} gets it on the event dispatch thread, or null.
         */
        default void documentation(CodeEditor editor, String key, Consumer<Documentation> done) {
            done.accept(null);
        }

        /**
         * Opens the source of what is documented.
         */
        default void openSource(CodeEditor editor, Documentation documentation) {
        }
    }

    /**
     * Extra painting for diffs, drawn behind the text: a background per line, highlighted character ranges, and thin
     * markers between lines where the other side has lines this one lacks.
     */
    interface Decorations {

        /**
         * The line's background, or null for none.
         */
        Color background(int line);

        /**
         * Character ranges to highlight as (start, end) pairs, or null.
         */
        int[] spans(int line);

        /**
         * The colour of the line's highlighted ranges.
         */
        Color spanColor(int line);

        /**
         * The colour of a thin marker on the top edge of a line ({@code line} may equal the line count, for the bottom
         * edge of the last line), or null for none.
         */
        Color markerAbove(int line);
    }

    private value record Link(int line, int start, int end) {
    }

    static final int TAB_SIZE = 4;
    private static final float LEFT_PADDING = 8f;
    private static final int EXTRA_LINES = 5;
    private static final int EXTRA_COLUMNS = 8;
    static final int MENU_MASK = menuShortcutMask();
    static final String MENU_KEY = (MENU_MASK == InputEvent.META_DOWN_MASK) ? "meta" : "ctrl";

    private final Document document;
    private final Highlighter highlighter;
    private final Host host;
    private float advance;
    private int lineHeight;
    private int baselineOffset;
    private final Timer caretTimer;
    private final Timer flashTimer;

    /**
     * How long after a call's {@code (} or comma its parameters show, so that they do not when typing goes on at once.
     */
    private static final int PARAMETERS_MILLIS = 400;

    /**
     * How long the mouse rests on a name before its documentation shows, as IntelliJ IDEA waits.
     */
    private static final int HOVER_MILLIS = 600;

    private final Timer parameterTimer = new Timer(PARAMETERS_MILLIS, _ -> askParameters());
    private final Timer hoverTimer = new Timer(HOVER_MILLIS, _ -> hover());

    /**
     * What a call takes, shown over it; null before it first is.
     */
    private ParameterPopup parameters;

    /**
     * Quick documentation; null before it first shows.
     */
    private DocumentationPopup documentation;

    /**
     * Whether the documentation of the completion chosen shows, as asked for while the list did.
     */
    private boolean documentCompletions;

    /**
     * Where the mouse rested when documentation was asked for, while it is still there.
     */
    private Pos hovered;
    private Gutter gutter;
    private Pos caret = new Pos(0, 0);
    private Pos anchor = caret;
    private double preferredVisualColumn = -1;

    /**
     * A caret besides the first, and the column it keeps to as it goes up and down, or -1.
     */
    private value record Extra(Selection selection, double preferred) {
    }

    /**
     * The carets besides {@link #caret}, which is the one scrolled to and completed at; most commands act at all.
     */
    private List<Extra> extras = List.of();

    /**
     * Whether a command is being run at one caret after another, so that moving it is not yet shown.
     */
    private boolean stepping;

    /**
     * Whether the mouse, held down, drags a caret that was added, or makes a selection of columns from {@link #columnFrom}.
     */
    private boolean addingCaret;
    private Point columnFrom;
    private final CaretCommands commands;

    /**
     * The live template being filled in, or null.
     */
    private TemplateSession template;
    private boolean caretOn = true;
    private int maxVisualColumns;
    private Dimension lastPreferredSize;
    private Link link;
    private Point lastMouse;
    private int flashLine = -1;

    /**
     * The light bulb on the caret's line, the sign that Alt+Enter offers something there, or null.
     */
    private Icon bulb;
    private boolean editable = true;
    private Decorations decorations;
    private IntFunction<Color> lineBackgrounds = _ -> null;
    private List<Found> found = List.of();

    /**
     * The problems javac found in the file, in order, underlined; they follow edits until the next analysis replaces
     * them.
     */
    private List<Squiggle> squiggles = List.of();

    /**
     * Code completion's list, made when first shown.
     */
    private CompletionPopup completion;

    /**
     * Where the {@code (} of a method or constructor completion was inserted, so a {@code )} typed at the {@code )} that
     * came with it steps over it; null when there is none.
     */
    private Pos completedParenthesis;
    private final List<IdeAction> boundActions = new ArrayList<>();

    /**
     * The bracket beside the caret and its partner, or null; worked out again when it is painted after the caret or the
     * text moved.
     */
    private Brackets.Match brackets;
    private boolean bracketsStale = true;

    /**
     * What is shown of folded imports, before the box that stands for the rest.
     */
    private static final String IMPORT = "import";

    /**
     * The blocks folded, and which rows the lines shown are on; nothing is folded unless the editor is foldable.
     */
    private final Folds folds;
    private boolean foldable;

    CodeEditor(Document document, Highlighter highlighter, Host host) {
        this.document = document;
        this.highlighter = highlighter;
        this.host = host;
        measure(Theme.editorFont());
        for (var line = 0; line < document.lineCount(); line++) {
            maxVisualColumns = Math.max(maxVisualColumns, visualColumn(document.line(line), Integer.MAX_VALUE));
        }
        // Added as a listener before the editor, so the folds have followed an edit before the editor asks about rows.
        folds = new Folds(document, TAB_SIZE, highlighter.language() == Language.JAVA);
        commands = new CaretCommands(this, highlighter);
        lastPreferredSize = getPreferredSize();
        setOpaque(true);
        setFocusable(true);
        setFocusTraversalKeysEnabled(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
        caretTimer = new Timer(530, _ -> {
            caretOn = !caretOn;
            repaintCaret();
        });
        flashTimer = new Timer(700, _ -> {
            flashLine = -1;
            repaint();
        });
        flashTimer.setRepeats(false);
        parameterTimer.setRepeats(false);
        hoverTimer.setRepeats(false);
        document.addListener(this);
        installKeyBindings();
        installListeners();
        Theme.follow(this, this::followFont);
    }

    /**
     * Stops following the document and stops the caret's blinking, for an editor that goes away while its document stays,
     * as a diff window's editor of a file open in a tab does.
     */
    void detach() {
        document.removeListener(this);
        endTemplate();
        highlighter.detach();
        caretTimer.stop();
        flashTimer.stop();
    }

    /**
     * Takes a font, and the width of its letters and the height of its lines.
     */
    private void measure(Font font) {
        setFont(font);
        var fontRenderContext = new FontRenderContext(null, true, true);
        advance = (float) font.getStringBounds("m", fontRenderContext).getWidth();
        var metrics = font.getLineMetrics("Mg", fontRenderContext);
        var textHeight = metrics.getAscent() + metrics.getDescent();
        lineHeight = Math.round(textHeight * 1.35f);
        baselineOffset = Math.round(((lineHeight - textHeight) / 2) + metrics.getAscent());
    }

    /**
     * Takes the editor font when another one is put in use, keeping the caret in view.
     */
    private void followFont() {
        var font = Theme.editorFont();
        if (font.equals(getFont())) {
            return;
        }
        measure(font);
        lastPreferredSize = getPreferredSize();
        revalidate();
        repaint();
        if (gutter != null) {
            gutter.setFont(font);
            gutter.revalidate();
            gutter.repaint();
        }
        SwingUtilities.invokeLater(this::scrollToCaret);
    }

    /**
     * Ctrl, or Cmd on macOS. Ctrl when headless, where the toolkit cannot tell.
     */
    private static int menuShortcutMask() {
        if (GraphicsEnvironment.isHeadless()) {
            return InputEvent.CTRL_DOWN_MASK;
        }
        return Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
    }

    void setGutter(Gutter gutter) {
        this.gutter = gutter;
    }

    /**
     * Lets blocks be folded, as in a file's editor; the diff and merge windows' editors keep every line shown, as they
     * line their sides up line by line.
     */
    void setFoldable(boolean foldable) {
        this.foldable = foldable;
        if (!foldable) {
            folds.unfoldAll();
            foldsChanged();
        }
    }

    boolean isFoldable() {
        return foldable;
    }

    Folds folds() {
        return folds;
    }

    /**
     * The top of the row a line is shown on (a hidden line: the row of the fold hiding it).
     */
    int topOf(int line) {
        return folds.rowOf(line) * lineHeight;
    }

    /**
     * Shows a light bulb on the caret's line, or none.
     */
    void setBulb(Icon icon) {
        if (bulb == icon) {
            return;
        }
        bulb = icon;
        repaint();
        if (gutter != null) {
            gutter.repaint();
        }
    }

    Icon bulb() {
        return bulb;
    }

    /**
     * Where the light bulb is drawn, in the caret line's indent; null when there is none, or the indent has no room for
     * it, when the gutter shows it.
     */
    Rectangle bulbBounds() {
        if (bulb == null) {
            return null;
        }
        var text = document.line(caret.line());
        var indent = 0;
        while ((indent < text.length()) && Character.isWhitespace(text.charAt(indent))) {
            indent++;
        }
        var left = Math.round(xForColumn(text, 0));
        if (xForColumn(text, indent) - left < bulb.getIconWidth() + 2) {
            return null;
        }
        var top = topOf(caret.line()) + ((lineHeight - bulb.getIconHeight()) / 2);
        return new Rectangle(left, top, bulb.getIconWidth(), bulb.getIconHeight());
    }

    /**
     * Shows what Alt+Enter offers at the caret, as a click on the light bulb does.
     */
    void showContextActions() {
        host.showContextActions(this);
    }

    /**
     * The line shown at a height, the first or last when above or below them all.
     */
    int lineAtY(int y) {
        return folds.lineAtRow(Math.max(0, y / lineHeight));
    }

    /**
     * The line shown at a height, or -1 when below the last row.
     */
    int shownLineAtY(int y) {
        var row = y / lineHeight;
        return ((y < 0) || (row >= folds.rowCount())) ? -1 : folds.lineAtRow(row);
    }

    /**
     * Folds the innermost block around the caret not folded yet; the caret, if hidden, moves to the end of the block's
     * first line. Pressed again it folds the block around that one.
     */
    void foldAtCaret() {
        if (!foldable) {
            return;
        }
        var start = folds.foldAround(caret.line());
        if (start < 0) {
            host.showMessage("There is no block to fold here: a block is a line followed by lines indented deeper, or Java imports");
            return;
        }
        afterFolding(start);
    }

    /**
     * Unfolds the fold on the caret's line.
     */
    void unfoldAtCaret() {
        if (foldable && folds.unfold(caret.line())) {
            foldsChanged();
        }
    }

    void foldAll() {
        if (foldable) {
            folds.foldAll();
            afterFolding(-1);
        }
    }

    /**
     * Folds the imports of a Java file, as when it opens.
     */
    void foldImports() {
        if (foldable && folds.foldImports()) {
            afterFolding(-1);
        }
    }

    void unfoldAll() {
        if (foldable) {
            folds.unfoldAll();
            foldsChanged();
        }
    }

    /**
     * Folds or unfolds the block a line starts, as a click on its arrow in the gutter does.
     */
    void toggleFold(int line) {
        if (!foldable) {
            return;
        }
        if (folds.isFolded(line)) {
            folds.unfold(line);
            foldsChanged();
        } else if (folds.fold(line)) {
            afterFolding(line);
        }
    }

    /**
     * Keeps the caret and the selection's anchor on lines shown after folding: a hidden one moves to the end of the
     * line of the fold that hides it, as does one on the part of an import that folding hides.
     */
    private void afterFolding(int start) {
        if (folds.isHidden(anchor.line())) {
            var line = folds.lineAtRow(folds.rowOf(anchor.line()));
            anchor = shownEnd(line);
        } else {
            anchor = Pos.min(anchor, shownEnd(anchor.line()));
        }
        foldsChanged();
        if (folds.isHidden(caret.line())) {
            var line = (start >= 0) ? start : folds.lineAtRow(folds.rowOf(caret.line()));
            moveCaret(shownEnd(line), hasSelection());
        } else if (shownEnd(caret.line()).isBefore(caret)) {
            moveCaret(shownEnd(caret.line()), hasSelection());
        }
    }

    /**
     * The part of a line that is shown: all of it, but for folded imports only the word {@code import} of the first,
     * as the box after it stands for what they all import.
     */
    private String shownText(int line) {
        var text = document.line(line);
        if (!folds.isFoldedImports(line)) {
            return text;
        }
        return text.substring(0, text.indexOf(IMPORT) + IMPORT.length());
    }

    /**
     * Where the caret is at the end of what is shown of a line.
     */
    private Pos shownEnd(int line) {
        return new Pos(line, shownText(line).length());
    }

    /**
     * Lays the editor out again after folds changed how many rows it has.
     */
    private void foldsChanged() {
        var preferredSize = getPreferredSize();
        if (!preferredSize.equals(lastPreferredSize)) {
            lastPreferredSize = preferredSize;
            revalidate();
        }
        repaint();
        if (gutter != null) {
            gutter.revalidate();
            gutter.repaint();
        }
    }

    /**
     * Turns typing, pasting, cutting and undo off or on. A read-only editor still allows selecting and copying.
     */
    void setEditable(boolean editable) {
        this.editable = editable;
    }

    boolean isEditable() {
        return editable;
    }

    /**
     * A stretch of text Find found, from {@code start} up to {@code end}.
     */
    value record Found(Pos start, Pos end) {
    }

    /**
     * Gives the stretches of text Find found, in order, a background; none clears them.
     */
    void setFound(List<Found> matches) {
        found = List.copyOf(matches);
        repaint();
    }

    List<Found> found() {
        return found;
    }

    /**
     * A problem in the text, from {@code start} up to {@code end} (equal when it is at one place), underlined with a
     * wavy line, red for an error and amber for a warning; its message is the underline's tooltip.
     */
    value record Squiggle(Pos start, Pos end, Severity severity, String message) {

        boolean error() {
            return severity == Severity.ERROR;
        }
    }

    /**
     * How a problem is underlined: an error with a red wave, a warning with an amber one, and a weak warning, a
     * suggestion, with a fainter amber one.
     */
    enum Severity {
        WEAK,
        WARNING,
        ERROR
    }

    /**
     * Underlines problems, which are sorted by where they start; none clears them.
     */
    void setSquiggles(List<Squiggle> problems) {
        var sorted = new ArrayList<>(problems);
        sorted.sort(Comparator.comparing(Squiggle::start));
        squiggles = List.copyOf(sorted);
        // An empty tooltip text registers the editor with the tooltip manager, which then asks getToolTipText.
        setToolTipText(squiggles.isEmpty() ? null : "");
        repaint();
    }

    List<Squiggle> squiggles() {
        return squiggles;
    }

    /**
     * The messages of the problems under the mouse, one per line, or null when it is on none.
     */
    @Override
    public String getToolTipText(MouseEvent event) {
        var at = charAt(event.getPoint());
        if (at == null) {
            var line = shownLineAtY(event.getY());
            if (line < 0) {
                return null;
            }
            at = new Pos(line, document.line(line).length());
        }
        var messages = new ArrayList<String>();
        for (var squiggle : squiggles) {
            if (covers(squiggle, at)) {
                messages.add(HTML.escape(squiggle.message()).replace("\n", "<br>"));
            }
        }
        return messages.isEmpty() ? null : "<html>" + String.join("<hr>", messages) + "</html>";
    }

    /**
     * Whether a squiggle is drawn under the character at a position: one at a single place is drawn under the character
     * there, or under the space after the line's end.
     */
    private boolean covers(Squiggle squiggle, Pos at) {
        var end = squiggle.end();
        if (squiggle.start().equals(end)) {
            end = new Pos(end.line(), end.column() + 1);
        }
        return (squiggle.start().compareTo(at) <= 0) && (at.compareTo(end) < 0);
    }

    /**
     * Shows code completion's list for the name that starts at {@code start}, filtered by what has been typed of it,
     * unless the caret has left the name since it was asked for; an import goes before line {@code importLine}. Returns
     * whether anything is shown.
     */
    boolean showCompletions(Pos start, List<CompletionPopup.Item> items, int importLine) {
        var typed = typedSince(start);
        if ((typed == null) || items.isEmpty()) {
            return false;
        }
        if (completion == null) {
            completion = new CompletionPopup(this, this::acceptCompletion);
        }
        return completion.show(start, items, importLine, typed);
    }

    /**
     * Whether the caret is still in the name that starts at {@code start}, with no selection: where it was when
     * completion was asked for, or further along the name.
     */
    boolean isTypingAt(Pos start) {
        return typedSince(start) != null;
    }

    boolean isCompleting() {
        return (completion != null) && completion.isShowing();
    }

    CompletionPopup completion() {
        return completion;
    }

    void hideCompletions() {
        if (completion != null) {
            completion.hide();
        }
    }

    /**
     * Shows what a call takes, unless the caret has left the call since that was asked.
     */
    void showParameters(ParameterInfo info) {
        var call = callAtCaret();
        if ((call == null) || !openOf(call).equals(info.open())) {
            return;
        }
        if (parameters == null) {
            parameters = new ParameterPopup(this);
        }
        parameters.show(info);
        parameters.setIndex(call.index());
    }

    ParameterPopup parameters() {
        return parameters;
    }

    private boolean showsParameters() {
        return (parameters != null) && parameters.isShowing();
    }

    void hideParameters() {
        parameterTimer.stop();
        if (parameters != null) {
            parameters.hide();
        }
    }

    /**
     * Asks for the parameters of the call at the caret, when it is still in one and the editor has the keyboard.
     */
    private void askParameters() {
        if (hasFocus()) {
            host.parameterInfo(this, false);
        }
    }

    private CallSite callAtCaret() {
        return CallSite.at(document.text(new Pos(0, 0), document.end()), offsetOf(caret));
    }

    private int offsetOf(Pos pos) {
        return document.text(new Pos(0, 0), pos).length();
    }

    private Pos openOf(CallSite call) {
        var before = document.text(new Pos(0, 0), document.end()).substring(0, call.open());
        var line = (int) before.chars().filter(c -> c == '\n').count();
        return new Pos(line, before.length() - before.lastIndexOf('\n') - 1);
    }

    /**
     * Has the parameters shown follow the caret: to another argument, to another call, or away when it is in none.
     */
    private void updateParameters() {
        if (!showsParameters()) {
            return;
        }
        var call = callAtCaret();
        if (call == null) {
            hideParameters();
        } else if (openOf(call).equals(parameters.open())) {
            if (parameters.setIndex(call.index())) {
                // Whether the argument left fits is told now.
                parameterTimer.restart();
            }
        } else {
            parameters.hide();
            host.parameterInfo(this, false);
        }
    }

    /**
     * Shows the documentation of the name at {@code pos}, asked for by the key or, {@code hover}, by the mouse resting on
     * it, unless it has left it since.
     */
    void showDocumentation(Pos pos, Documentation found, boolean hover) {
        if (hover && ((hovered == null) || !hovered.equals(pos))) {
            return;
        }
        documentation().showAt(wordBounds(pos), found, hover);
    }

    /**
     * The documentation's popup, showing or not.
     */
    DocumentationPopup documentation() {
        if (documentation == null) {
            documentation = new DocumentationPopup(this, new DocumentationPopup.Actions() {
                @Override
                public void follow(String key, Consumer<Documentation> done) {
                    host.documentation(CodeEditor.this, key, done);
                }

                @Override
                public void openSource(Documentation shown) {
                    host.openSource(CodeEditor.this, shown);
                }
            });
        }
        return documentation;
    }

    private boolean showsDocumentation() {
        return (documentation != null) && documentation.isShowing();
    }

    void hideDocumentation() {
        hovered = null;
        hoverTimer.stop();
        if (documentation != null) {
            documentation.hide();
        }
    }

    /**
     * Quick Documentation: of the completion chosen, while the list shows, and of each chosen after it; else of the name
     * at the caret, or the call it is in.
     */
    private void quickDocumentation() {
        if (showsDocumentation() && !documentation.isByMouse()) {
            documentCompletions = false;
            hideDocumentation();
            return;
        }
        if (isCompleting()) {
            documentCompletions = true;
            documentCompletion();
            return;
        }
        host.documentation(this, caret, false);
    }

    /**
     * Shows the documentation of the completion chosen beside the list, once the user asked for one.
     */
    private void documentCompletion() {
        if (!documentCompletions || !isCompleting()) {
            return;
        }
        var chosen = completion.selected();
        var key = (chosen == null) ? null : chosen.completion().key();
        if (key == null) {
            hideDocumentation();
            return;
        }
        host.documentation(this, key, found -> {
            if (isCompleting() && documentCompletions && (completion.selected() == chosen)) {
                if (found == null) {
                    hideDocumentation();
                } else {
                    documentation().showBeside(completion.view(), found);
                }
            }
        });
    }

    /**
     * Where the name at a position is, in the editor.
     */
    private Rectangle wordBounds(Pos pos) {
        var line = document.line(pos.line());
        var start = Math.min(pos.column(), line.length());
        var end = start;
        while ((start > 0) && Character.isJavaIdentifierPart(line.charAt(start - 1))) {
            start--;
        }
        while ((end < line.length()) && Character.isJavaIdentifierPart(line.charAt(end))) {
            end++;
        }
        var left = Math.round(xFor(new Pos(pos.line(), start)));
        var right = Math.round(xFor(new Pos(pos.line(), end)));
        return new Rectangle(left, topOf(pos.line()), Math.max(1, right - left), lineHeight);
    }

    /**
     * Hands a key to the documentation while it shows: the arrows and Page Up and Page Down scroll it, Escape closes it,
     * and any other but a modifier closes it and does what it does. Returns whether it took the key.
     */
    private boolean documentationKey(KeyEvent event) {
        if (!showsDocumentation() || isCompleting()) {
            return false;
        }
        var plain = event.getModifiersEx() == 0;
        switch (event.getKeyCode()) {
            case KeyEvent.VK_ESCAPE -> hideDocumentation();
            case KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN -> {
                if (!plain || documentation.isByMouse()) {
                    hideDocumentation();
                    return false;
                }
                var down = (event.getKeyCode() == KeyEvent.VK_DOWN) || (event.getKeyCode() == KeyEvent.VK_PAGE_DOWN);
                var pages = (event.getKeyCode() == KeyEvent.VK_PAGE_UP) || (event.getKeyCode() == KeyEvent.VK_PAGE_DOWN);
                documentation.scroll(down ? 1 : -1, pages);
            }
            case KeyEvent.VK_CONTROL, KeyEvent.VK_SHIFT, KeyEvent.VK_ALT, KeyEvent.VK_META, KeyEvent.VK_ALT_GRAPH -> {
                return false;
            }
            default -> {
                // The key that shows documentation hides it itself.
                if (!Keymap.current().keys(IdeAction.QUICK_DOCUMENTATION).contains(KeyStroke.getKeyStrokeForEvent(event))) {
                    hideDocumentation();
                }
                return false;
            }
        }
        return true;
    }

    /**
     * The mouse rests in the editor: shows the documentation of the name under it, when it is on one with no problem,
     * whose message shows there instead.
     */
    private void hover() {
        var at = (lastMouse == null) ? null : charAt(lastMouse);
        if ((at == null) || !hasFocus() || isCompleting() || showsParameters() || !CodeStyles.insight().documentationOnHover()) {
            return;
        }
        var line = document.line(at.line());
        var onName = (at.column() < line.length()) && Character.isJavaIdentifierPart(line.charAt(at.column()));
        for (var squiggle : squiggles) {
            onName &= !covers(squiggle, at);
        }
        if (onName && (!showsDocumentation() || documentation.isByMouse())) {
            hovered = at;
            host.documentation(this, at, true);
        }
    }

    /**
     * The mouse moved: documentation it brought up goes when it leaves both that and its name, and the wait for the next
     * starts again.
     */
    private void hoverMoved() {
        if (showsDocumentation() && documentation.isByMouse() && !documentation.isUnderMouse()) {
            hideDocumentation();
        }
        if (!showsDocumentation()) {
            hovered = null;
            hoverTimer.restart();
        }
    }

    /**
     * What has been typed of a name from {@code start} to the caret, or null when the caret is not in it.
     */
    private String typedSince(Pos start) {
        if (hasSelection() || (caret.line() != start.line()) || (caret.column() < start.column())) {
            return null;
        }
        var line = document.line(caret.line());
        if (caret.column() > line.length()) {
            return null;
        }
        var typed = line.substring(start.column(), caret.column());
        for (var i = 0; i < typed.length(); i++) {
            if (!Character.isJavaIdentifierPart(typed.charAt(i))) {
                return null;
            }
        }
        return typed;
    }

    /**
     * Filters the list as the name is typed, and hides it when the caret leaves the name.
     */
    private void updateCompletion() {
        if (!isCompleting()) {
            return;
        }
        var typed = typedSince(completion.start());
        if (typed == null) {
            completion.hide();
            hideDocumentation();
        } else {
            completion.filter(typed);
            documentCompletion();
        }
    }

    /**
     * Puts the chosen completion in place of what has been typed of the name, with its import when it needs one; a
     * method's {@code ()} is left out when a {@code (} follows already.
     */
    void acceptCompletion() {
        if (!isCompleting()) {
            return;
        }
        var item = completion.selected();
        var start = completion.start();
        var importLine = completion.importLine();
        completion.hide();
        hideDocumentation();
        if ((item == null) || !editable) {
            return;
        }
        if (!extras.isEmpty()) {
            completeEach(item, caret.column() - start.column());
            return;
        }
        var end = caret;
        if (item.importText() != null) {
            var at = new Pos(Math.min(importLine, document.lineCount()), 0);
            replace(at, at, item.importText());
            var added = (int) item.importText().chars().filter(c -> c == '\n').count();
            if (at.line() <= start.line()) {
                start = new Pos(start.line() + added, start.column());
                end = new Pos(end.line() + added, end.column());
            }
        }
        var insert = item.completion().insert();
        var caretIn = item.completion().caret();
        var line = document.line(end.line());
        var parenthesisFollows = (end.column() < line.length()) && (line.charAt(end.column()) == '(');
        if (insert.endsWith("()") && parenthesisFollows) {
            insert = insert.substring(0, insert.length() - 2);
            caretIn = insert.length() + 1;
        }
        replace(start, end, insert);
        moveCaretTo(new Pos(start.line(), start.column() + caretIn));
        var inside = insert.endsWith("()") && (caretIn == insert.length() - 1);
        completedParenthesis = inside ? new Pos(start.line(), start.column() + insert.length() - 2) : null;
        if (inside && CodeStyles.insight().parametersAsTyped()) {
            host.parameterInfo(this, false);
        }
    }

    /**
     * Puts a completion in at every caret, in place of the {@code typed} characters before each.
     */
    private void completeEach(CompletionPopup.Item item, int typed) {
        var insert = item.completion().insert();
        var back = insert.length() - item.completion().caret();
        editEach(each -> {
            var from = new Pos(each.caret().line(), Math.max(0, each.caret().column() - typed));
            return new Document.Change(from, each.caret(), insert);
        }, false);
        if (back > 0) {
            var inside = selections().stream()
                .map(Selection::caret)
                .map(each -> Selection.at(new Pos(each.line(), each.column() - back)))
                .toList();
            setSelections(inside);
        }
    }

    /**
     * Hands a key to the completion list while it is shown: Up, Down, Page Up and Page Down choose, Enter and Tab
     * accept, Escape closes. Returns whether the list took it.
     */
    private boolean completionKey(KeyEvent event) {
        if (!isCompleting() || (event.getModifiersEx() != 0)) {
            return false;
        }
        switch (event.getKeyCode()) {
            case KeyEvent.VK_UP -> completion.move(-1);
            case KeyEvent.VK_DOWN -> completion.move(1);
            case KeyEvent.VK_PAGE_UP -> completion.move(-completion.page());
            case KeyEvent.VK_PAGE_DOWN -> completion.move(completion.page());
            case KeyEvent.VK_ENTER, KeyEvent.VK_TAB -> acceptCompletion();
            case KeyEvent.VK_ESCAPE -> {
                completion.hide();
                hideDocumentation();
            }
            default -> {
                return false;
            }
        }
        documentCompletion();
        return true;
    }

    /**
     * Whether a {@code )} typed now steps over the one a completion inserted: the caret is before it, and the
     * parentheses typed since its {@code (} are balanced.
     */
    private boolean stepsOverParenthesis() {
        var open = completedParenthesis;
        if ((open == null) || (caret.line() != open.line()) || (caret.column() <= open.column()) || hasSelection()) {
            return false;
        }
        var line = document.line(caret.line());
        if ((caret.column() >= line.length()) || (line.charAt(caret.column()) != ')') || (line.charAt(open.column()) != '(')) {
            return false;
        }
        var depth = 0;
        for (var i = open.column() + 1; i < caret.column(); i++) {
            var c = line.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
            if (depth < 0) {
                return false;
            }
        }
        return depth == 0;
    }

    /**
     * Moves the caret to the next problem after it, going round after the last, and says what it is.
     */
    void goToNextProblem() {
        goToProblem(true);
    }

    /**
     * Moves the caret to the problem before it, going round before the first, and says what it is.
     */
    void goToPreviousProblem() {
        goToProblem(false);
    }

    private void goToProblem(boolean forward) {
        if (squiggles.isEmpty()) {
            host.showMessage("There are no problems in this file");
            return;
        }
        Squiggle target = null;
        if (forward) {
            for (var squiggle : squiggles) {
                if (squiggle.start().compareTo(caret) > 0) {
                    target = squiggle;
                    break;
                }
            }
        } else {
            for (var squiggle : squiggles.reversed()) {
                if (squiggle.start().compareTo(caret) < 0) {
                    target = squiggle;
                    break;
                }
            }
        }
        if (target == null) {
            target = forward ? squiggles.getFirst() : squiggles.getLast();
        }
        moveCaretTo(document.clamp(target.start()));
        showPosition(caret, false);
        var message = target.message().lines().findFirst().orElse("");
        host.showMessage((target.error() ? "Error: " : "Warning: ") + message);
    }

    /**
     * Moves the squiggles after an edit: those below it by the lines it added or removed; those on lines it changed
     * stay when it replaced lines one for one (typing on a line), and go when it added or removed lines there.
     */
    private void shiftSquiggles(int firstLine, int removedLines, int insertedLines) {
        if (squiggles.isEmpty()) {
            return;
        }
        var delta = insertedLines - removedLines;
        var kept = new ArrayList<Squiggle>();
        for (var squiggle : squiggles) {
            var start = squiggle.start();
            var end = squiggle.end();
            if (end.line() < firstLine) {
                kept.add(squiggle);
            } else if (start.line() >= firstLine + removedLines) {
                var moved = new Pos(start.line() + delta, start.column());
                kept.add(new Squiggle(moved, new Pos(end.line() + delta, end.column()), squiggle.severity(), squiggle.message()));
            } else if (delta == 0) {
                kept.add(squiggle);
            }
        }
        squiggles = List.copyOf(kept);
        if (squiggles.isEmpty()) {
            setToolTipText(null);
        }
    }

    /**
     * Selects a stretch of text, with the caret at its end, scrolling it into view.
     */
    void select(Pos start, Pos end) {
        moveCaret(start, false);
        moveCaret(end, true);
    }

    /**
     * Replaces a stretch of text as one change that undo takes back, and puts the caret after the new text. Does
     * nothing in a read-only editor.
     */
    void replace(Pos start, Pos end, String text) {
        if (!editable) {
            return;
        }
        moveCaret(document.replace(start, end, text, caret), false);
    }

    void setDecorations(Decorations decorations) {
        this.decorations = decorations;
        repaint();
    }

    /**
     * Gives lines a background of their own, under the diff decorations: a breakpoint's line, the line a debugged
     * program stopped at. The function returns null for a plain line.
     */
    void setLineBackgrounds(IntFunction<Color> backgrounds) {
        lineBackgrounds = backgrounds;
        repaint();
    }

    public Document document() {
        return document;
    }

    float advance() {
        return advance;
    }

    int lineHeight() {
        return lineHeight;
    }

    int baselineOffset() {
        return baselineOffset;
    }

    public Pos caret() {
        return caret;
    }

    public boolean hasLink() {
        return link != null;
    }

    /**
     * Returns the point just below a position, where a popup about it can appear.
     */
    Point pointBelow(Pos pos) {
        return new Point(Math.round(xFor(pos)), topOf(pos.line()) + lineHeight);
    }

    /**
     * Returns the point in the middle of the character at a position.
     */
    public Point pointAt(Pos pos) {
        return new Point(Math.round(xFor(pos) + (advance / 2)), topOf(pos.line()) + (lineHeight / 2));
    }

    /**
     * Moves the caret to a position, scrolls it to the middle of the view and, if asked, briefly highlights its line.
     */
    public void showPosition(Pos pos, boolean flash) {
        showPosition(pos, flash, 5);
    }

    private void showPosition(Pos pos, boolean flash, int attemptsLeft) {
        if ((!isShowing() || (getVisibleRect().height == 0)) && (attemptsLeft > 0)) {
            // A newly opened tab is not laid out yet: try again once it is.
            SwingUtilities.invokeLater(() -> showPosition(pos, flash, attemptsLeft - 1));
            return;
        }
        var target = document.clamp(pos);
        moveCaret(target, false);
        var visible = getVisibleRect();
        var y = Math.max(0, topOf(target.line()) - ((visible.height - lineHeight) / 2));
        var x = Math.max(0, Math.round(xFor(target) - (advance * 4)));
        scrollRectToVisible(new Rectangle(x, y, Math.round(advance * 8), visible.height));
        if (flash) {
            flashLine = target.line();
            flashTimer.restart();
        }
        requestFocusInWindow();
    }

    @Override
    public void linesChanged(int firstLine, int removedLines, int insertedLines) {
        for (var line = firstLine; line < firstLine + insertedLines; line++) {
            maxVisualColumns = Math.max(maxVisualColumns, visualColumn(document.line(line), Integer.MAX_VALUE));
        }
        caret = document.clamp(caret);
        anchor = document.clamp(anchor);
        if (!extras.isEmpty()) {
            extras = extras.stream().map(this::clamped).toList();
        }
        link = null;
        bracketsStale = true;
        shiftSquiggles(firstLine, removedLines, insertedLines);
        folds.reveal(caret.line());
        var preferredSize = getPreferredSize();
        if (!preferredSize.equals(lastPreferredSize)) {
            lastPreferredSize = preferredSize;
            revalidate();
            // Lay out now, so that scrolling to a newly added line works straight away.
            var scrollPane = SwingUtilities.getAncestorOfClass(JScrollPane.class, this);
            if (scrollPane != null) {
                scrollPane.validate();
            }
        }
        repaint();
        if (gutter != null) {
            gutter.repaint();
        }
        if (showsParameters()) {
            // Other methods may fit what is typed now.
            parameterTimer.restart();
        }
        host.documentChanged(this);
    }

    static void applyTextHints(Graphics2D g) {
        var desktopHints = Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
        if (desktopHints instanceof Map<?, ?> hints) {
            g.addRenderingHints(hints);
        } else {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        }
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        var g = (Graphics2D) graphics;
        applyTextHints(g);
        var clip = g.getClipBounds();
        g.setColor(Theme.color(Key.BACKGROUND));
        g.fillRect(clip.x, clip.y, clip.width, clip.height);
        g.setFont(getFont());
        var firstRow = Math.max(0, clip.y / lineHeight);
        var lastRow = Math.min(folds.rowCount() - 1, (clip.y + clip.height) / lineHeight);
        var selections = selections();
        var hasSelection = selections.stream().anyMatch(each -> !each.isEmpty());
        var match = brackets();
        var line = folds.lineAtRow(firstRow);
        for (var row = firstRow; (row <= lastRow) && (line < document.lineCount()); row++, line = folds.nextShown(line)) {
            var top = row * lineHeight;
            var text = shownText(line);
            var background = (decorations == null) ? null : decorations.background(line);
            if (background == null) {
                background = lineBackgrounds.apply(line);
            }
            if (line == flashLine) {
                g.setColor(Theme.color(Key.FLASH));
                g.fillRect(clip.x, top, clip.width, lineHeight);
            } else if (background != null) {
                g.setColor(background);
                g.fillRect(clip.x, top, clip.width, lineHeight);
            } else if (editable && !hasSelection && hasCaretOn(selections, line)) {
                g.setColor(Theme.color(Key.CURRENT_LINE));
                g.fillRect(clip.x, top, clip.width, lineHeight);
            }
            if (decorations != null) {
                paintSpans(g, line, text, top);
            }
            paintFound(g, line, text, top);
            paintBrackets(g, match, line, text, top);
            for (var each : selections) {
                if (hasSelection && !each.isEmpty() && (line >= each.start().line()) && (line <= each.end().line())) {
                    paintSelection(g, line, text, top, each.start(), each.end());
                }
            }
            if (folds.isFoldedImports(line)) {
                // The line's text is drawn whole, and cut off where the box follows.
                var cut = (Graphics2D) g.create();
                cut.clipRect(clip.x, top, Math.round(xForColumn(text, text.length())) - clip.x, lineHeight);
                paintText(cut, line, document.line(line), top + baselineOffset, clip.x, clip.x + clip.width);
                cut.dispose();
            } else {
                paintText(g, line, text, top + baselineOffset, clip.x, clip.x + clip.width);
            }
            paintSquiggles(g, line, text, top);
            if (folds.isFolded(line)) {
                paintPlaceholder(g, line, text, top);
            }
        }
        if (decorations != null) {
            // Only the diff and merge windows have decorations, and they fold nothing: rows are lines.
            for (var marked = firstRow; marked <= lastRow + 1; marked++) {
                var marker = decorations.markerAbove(marked);
                if (marker != null) {
                    g.setColor(marker);
                    g.fillRect(clip.x, (marked * lineHeight) - 1, clip.width, 2);
                }
            }
        }
        var bulbAt = bulbBounds();
        if (bulbAt != null) {
            bulb.paintIcon(this, g, bulbAt.x, bulbAt.y);
        }
        if (caretOn && hasFocus() && editable) {
            g.setColor(Theme.color(Key.CARET));
            for (var each : selections) {
                g.fillRect(Math.round(xFor(each.caret())), topOf(each.caret().line()), 2, lineHeight);
            }
        }
    }

    private static boolean hasCaretOn(List<Selection> selections, int line) {
        for (var each : selections) {
            if (each.caret().line() == line) {
                return true;
            }
        }
        return false;
    }

    /**
     * The box after a folded block's first line that stands for its hidden lines; a click on it unfolds them.
     */
    private Rectangle2D.Float placeholder(int line, String text) {
        var left = xForColumn(text, text.length()) + advance;
        return new Rectangle2D.Float(left, topOf(line) + 2, advance * 3, lineHeight - 4);
    }

    private void paintPlaceholder(Graphics2D g, int line, String text, int top) {
        var box = placeholder(line, text);
        box.y = top + 2;
        g.setColor(Theme.color(Key.CURRENT_LINE));
        g.fill(box);
        g.setColor(Theme.color(Key.LINE_NUMBER));
        g.draw(box);
        g.drawString("…", box.x + advance, top + baselineOffset);
        if (hidesError(line, text.length())) {
            g.setColor(underline(Severity.ERROR));
            paintWave(g, box.x, box.x + box.width, top + lineHeight - 3);
        }
    }

    /**
     * Whether an error is underlined in what the fold at a line hides, from {@code column} of the line on.
     */
    private boolean hidesError(int line, int column) {
        var from = new Pos(line, column);
        var to = new Pos(folds.end(line) + 1, 0);
        for (var squiggle : squiggles) {
            if ((squiggle.severity() == Severity.ERROR) && !squiggle.start().isBefore(from) && squiggle.start().isBefore(to)) {
                return true;
            }
        }
        return false;
    }

    private void paintSpans(Graphics2D g, int line, String text, int top) {
        var spans = decorations.spans(line);
        if (spans == null) {
            return;
        }
        g.setColor(decorations.spanColor(line));
        for (var i = 0; i + 1 < spans.length; i += 2) {
            var left = xForColumn(text, Math.min(spans[i], text.length()));
            var right = xForColumn(text, Math.min(spans[i + 1], text.length()));
            g.fill(new Rectangle2D.Float(left, top, Math.max(right - left, 2f), lineHeight));
        }
    }

    /**
     * Paints the background of what Find found on a line: the first match that reaches the line is found by halving.
     */
    private void paintFound(Graphics2D g, int line, String text, int top) {
        if (found.isEmpty()) {
            return;
        }
        var low = 0;
        var high = found.size();
        while (low < high) {
            var middle = (low + high) >>> 1;
            if (found.get(middle).end().line() < line) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        g.setColor(Theme.color(Key.SEARCH_MATCH));
        for (var i = low; (i < found.size()) && (found.get(i).start().line() <= line); i++) {
            var match = found.get(i);
            var from = (match.start().line() == line) ? match.start().column() : 0;
            var to = (match.end().line() == line) ? match.end().column() : text.length();
            var left = xForColumn(text, Math.min(from, text.length()));
            var right = xForColumn(text, Math.min(to, text.length()));
            if (match.end().line() > line) {
                right += advance;
            }
            g.fill(new Rectangle2D.Float(left, top, Math.max(right - left, 2f), lineHeight));
        }
    }

    /**
     * Underlines the problems on a line with a wavy line along the bottom of its row; warnings first, so an error on the
     * same text shows on top.
     */
    private void paintSquiggles(Graphics2D g, int line, String text, int top) {
        if (squiggles.isEmpty()) {
            return;
        }
        for (var severity : Severity.values()) {
            g.setColor(underline(severity));
            for (var squiggle : squiggles) {
                if ((squiggle.severity() != severity) || (squiggle.start().line() > line) || (squiggle.end().line() < line)) {
                    continue;
                }
                var from = (squiggle.start().line() == line) ? Math.min(squiggle.start().column(), text.length()) : 0;
                var to = (squiggle.end().line() == line) ? Math.min(squiggle.end().column(), text.length()) : text.length();
                var left = xForColumn(text, from);
                var right = xForColumn(text, to);
                if (right - left < advance) {
                    right = left + advance;
                }
                paintWave(g, left, right, top + lineHeight - 3);
            }
        }
    }

    /**
     * The colour of a severity's wave: a weak warning's is the warning's, fainter.
     */
    private static Color underline(Severity severity) {
        return switch (severity) {
            case ERROR -> Theme.color(Key.ERROR_UNDERLINE);
            case WARNING -> Theme.color(Key.WARNING_UNDERLINE);
            case WEAK -> {
                var warning = Theme.color(Key.WARNING_UNDERLINE);
                yield new Color(warning.getRed(), warning.getGreen(), warning.getBlue(), 120);
            }
        };
    }

    private static void paintWave(Graphics2D g, float left, float right, int y) {
        var wave = new Path2D.Float();
        wave.moveTo(left, y + 1);
        var up = true;
        for (var x = left + 2; x < right + 2; x += 2) {
            wave.lineTo(x, up ? y - 1 : y + 1);
            up = !up;
        }
        var stroke = g.getStroke();
        g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(wave);
        g.setStroke(stroke);
    }

    /**
     * Paints the background of the caret's bracket and its partner on a line, or of a bracket nothing pairs with.
     */
    private void paintBrackets(Graphics2D g, Brackets.Match match, int line, String text, int top) {
        switch (match) {
            case null -> {
            }
            case Brackets.Matched(var bracket, var partner) -> {
                g.setColor(Theme.color(Key.BRACKET_MATCH));
                paintCharacter(g, bracket, line, text, top);
                paintCharacter(g, partner, line, text, top);
            }
            case Brackets.Unmatched(var bracket) -> {
                g.setColor(Theme.color(Key.BRACKET_UNMATCHED));
                paintCharacter(g, bracket, line, text, top);
            }
        }
    }

    private void paintCharacter(Graphics2D g, Pos pos, int line, String text, int top) {
        if ((pos.line() == line) && (pos.column() < text.length())) {
            var left = xForColumn(text, pos.column());
            var right = xForColumn(text, pos.column() + 1);
            g.fill(new Rectangle2D.Float(left, top, right - left, lineHeight));
        }
    }

    /**
     * The bracket beside the caret and what pairs with it, or null when the caret is beside no bracket.
     */
    Brackets.Match brackets() {
        if (bracketsStale) {
            brackets = Brackets.at(highlighter, document, caret);
            bracketsStale = false;
        }
        return brackets;
    }

    /**
     * Moves the caret to the bracket that pairs with the one beside it: from just before a bracket to just before its
     * partner, from just after one to just after its partner, so pressing it again comes back.
     */
    void goToMatchingBracket() {
        if (!(brackets() instanceof Brackets.Matched(var bracket, var partner))) {
            host.showMessage("There is no matching bracket beside the caret");
            return;
        }
        var after = !bracket.equals(caret);
        moveCaret(after ? new Pos(partner.line(), partner.column() + 1) : partner, false);
    }

    /**
     * Comments the lines of the selection, or the caret's line, with the language's line comment, or takes their
     * comments off when all are commented; one change that undo takes back. Without a selection the caret then moves
     * down a line, so lines can be commented one after another.
     */
    void toggleLineComment() {
        if (!editable) {
            return;
        }
        var marker = highlighter.language().lineComment();
        if (marker == null) {
            host.showMessage(highlighter.language().name() + " has no line comments");
            return;
        }
        if (!extras.isEmpty()) {
            commands.toggleLineComments(marker);
            return;
        }
        var hadSelection = hasSelection();
        var firstLine = selectionStart().line();
        var lastLine = selectionEnd().line();
        if (hadSelection && (selectionEnd().column() == 0) && (lastLine > firstLine)) {
            lastLine--;
        }
        var toggled = LineComments.toggle(document.lines().subList(firstLine, lastLine + 1), marker);
        var end = new Pos(lastLine, document.line(lastLine).length());
        document.replace(new Pos(firstLine, 0), end, String.join("\n", toggled.lines()), caret);
        var newAnchor = moved(toggled, firstLine, lastLine, anchor);
        var newCaret = moved(toggled, firstLine, lastLine, caret);
        if (hadSelection) {
            anchor = newAnchor;
            moveCaret(newCaret, true);
        } else if (newCaret.line() < document.lineCount() - 1) {
            moveCaret(new Pos(newCaret.line() + 1, newCaret.column()), false);
        } else {
            moveCaret(newCaret, false);
        }
    }

    private static Pos moved(LineComments.Toggled toggled, int firstLine, int lastLine, Pos pos) {
        if ((pos.line() < firstLine) || (pos.line() > lastLine)) {
            return pos;
        }
        return new Pos(pos.line(), toggled.column(pos.line() - firstLine, pos.column()));
    }

    private void paintSelection(Graphics2D g, int line, String text, int top, Pos start, Pos end) {
        var from = (line == start.line()) ? start.column() : 0;
        var to = (line == end.line()) ? end.column() : text.length();
        var left = xForColumn(text, from);
        var right = xForColumn(text, to);
        if (line < end.line()) {
            // The line break is selected too.
            right += advance;
        }
        g.setColor(Theme.color(Key.SELECTION));
        g.fill(new Rectangle2D.Float(left, top, right - left, lineHeight));
    }

    /**
     * Draws a line's tokens, merging neighbours of the same colour (and the spaces between them) into one string.
     */
    private void paintText(Graphics2D g, int line, String text, float baseline, int clipLeft, int clipRight) {
        var tokens = highlighter.tokens(line);
        var visual = 0;
        var offset = 0;
        var i = 0;
        while (i < tokens.length) {
            var start = tokens[i];
            var end = tokens[i + 1];
            var color = colorOf(line, start, tokens[i + 2]);
            var j = i + 3;
            while ((j < tokens.length) && (colorOf(line, tokens[j], tokens[j + 2]) == color) && isSpaces(text, end, tokens[j])) {
                end = tokens[j + 1];
                j += 3;
            }
            visual = advanceVisual(text, offset, start, visual);
            var x = LEFT_PADDING + (visual * advance);
            if (x > clipRight) {
                return;
            }
            var endVisual = advanceVisual(text, start, end, visual);
            var endX = LEFT_PADDING + (endVisual * advance);
            if (endX >= clipLeft) {
                g.setColor(color);
                drawRun(g, text, start, end, visual, baseline, clipLeft, clipRight);
                if (color == Theme.color(Key.LINK)) {
                    g.fill(new Rectangle2D.Float(x, baseline + 2, endX - x, 1));
                }
            }
            visual = endVisual;
            offset = end;
            i = j;
        }
    }

    private Color colorOf(int line, int start, int style) {
        if ((link != null) && (link.line() == line) && (link.start() == start)) {
            return Theme.color(Key.LINK);
        }
        return Theme.scheme().style(style);
    }

    private static boolean isSpaces(String text, int from, int to) {
        for (var k = from; k < to; k++) {
            if (text.charAt(k) != ' ') {
                return false;
            }
        }
        return true;
    }

    /**
     * Draws text that may contain tabs, as segments between them, each at its column on the grid.
     */
    private void drawRun(Graphics2D g, String text, int start, int end, int visual, float baseline, int clipLeft, int clipRight) {
        var segmentStart = start;
        var segmentVisual = visual;
        for (var k = start; k <= end; k++) {
            if ((k < end) && (text.charAt(k) != '\t')) {
                continue;
            }
            if (k > segmentStart) {
                drawSegment(g, text, segmentStart, k, segmentVisual, baseline, clipLeft, clipRight);
            }
            if (k < end) {
                segmentVisual = advanceVisual(text, segmentStart, k + 1, segmentVisual);
                segmentStart = k + 1;
            }
        }
    }

    /**
     * Draws text without tabs, cut down to the columns inside the clip, so a very long line costs no more than a short one.
     */
    private void drawSegment(Graphics2D g, String text, int start, int end, int visual, float baseline, int clipLeft, int clipRight) {
        var firstColumn = (int) Math.floor((clipLeft - LEFT_PADDING) / advance) - 1;
        var lastColumn = (int) Math.ceil((clipRight - LEFT_PADDING) / advance) + 1;
        var from = Math.max(start, start + (firstColumn - visual));
        var to = Math.min(end, start + (lastColumn - visual));
        if (from >= to) {
            return;
        }
        g.drawString(text.substring(from, to), LEFT_PADDING + ((visual + (from - start)) * advance), baseline);
    }

    private float xFor(Pos pos) {
        return xForColumn(document.line(pos.line()), pos.column());
    }

    private float xForColumn(String text, int column) {
        return LEFT_PADDING + (visualColumn(text, column) * advance);
    }

    static int visualColumn(String text, int column) {
        return advanceVisual(text, 0, Math.min(column, text.length()), 0);
    }

    private static int advanceVisual(String text, int from, int to, int visual) {
        var result = visual;
        for (var k = from; k < to; k++) {
            if (text.charAt(k) == '\t') {
                result += TAB_SIZE - (result % TAB_SIZE);
            } else {
                result++;
            }
        }
        return result;
    }

    /**
     * Returns the character offset nearest to a visual column, rounding to the closer character boundary.
     */
    private static int columnForVisual(String text, double visual) {
        var current = 0;
        for (var i = 0; i < text.length(); i++) {
            var width = (text.charAt(i) == '\t') ? TAB_SIZE - (current % TAB_SIZE) : 1;
            if (visual < current + (width / 2.0)) {
                return i;
            }
            current += width;
        }
        return text.length();
    }

    /**
     * Returns the caret position nearest to a point.
     */
    private Pos posAt(Point point) {
        var line = lineAtY(point.y);
        var visual = (point.x - LEFT_PADDING) / advance;
        return new Pos(line, columnForVisual(shownText(line), visual));
    }

    /**
     * Returns the position of the character under a point, or null when the point is past the end of the text.
     */
    private Pos charAt(Point point) {
        var line = shownLineAtY(point.y);
        if (line < 0) {
            return null;
        }
        var text = shownText(line);
        var visual = (point.x - LEFT_PADDING) / advance;
        var current = 0;
        for (var i = 0; i < text.length(); i++) {
            var width = (text.charAt(i) == '\t') ? TAB_SIZE - (current % TAB_SIZE) : 1;
            if ((visual >= current) && (visual < current + width)) {
                return new Pos(line, i);
            }
            current += width;
        }
        return null;
    }

    /**
     * Makes {@code changes} to the text as one step that undo takes back, as Reformat Code and Optimize Imports do; the
     * caret and the selection stay with the text around them. Says whether the text could be changed.
     */
    boolean applyChanges(List<Document.Change> changes) {
        if (!editable) {
            return false;
        }
        var hadSelection = hasSelection();
        var newAnchor = Document.movedBy(changes, anchor);
        var newCaret = document.replaceAll(changes, caret);
        if (hadSelection) {
            anchor = document.clamp(newAnchor);
        }
        moveCaret(newCaret, hadSelection);
        return true;
    }

    Pos selectionStart() {
        return Pos.min(anchor, caret);
    }

    Pos selectionEnd() {
        return Pos.max(anchor, caret);
    }

    boolean hasSelection() {
        return !anchor.equals(caret);
    }

    /**
     * Puts the caret at a position, clearing the selection.
     */
    void moveCaretTo(Pos pos) {
        moveCaret(pos, false);
    }

    private void moveCaret(Pos pos, boolean select) {
        moveCaret(pos, select, true);
    }

    /**
     * Scrolls the caret into view, with a few letters on either side of it.
     */
    private void scrollToCaret() {
        scrollRectToVisible(new Rectangle(
            Math.max(0, Math.round(xFor(caret) - (advance * 4))),
            topOf(caret.line()),
            Math.round(advance * 8),
            lineHeight
        ));
    }

    /**
     * Moves the caret, and takes the others away; while a command is run at one caret after another, only the one it is run
     * at.
     */
    private void moveCaret(Pos pos, boolean select, boolean resetPreferredColumn) {
        if (stepping) {
            caret = document.clamp(pos);
            if (!select) {
                anchor = caret;
            }
            if (resetPreferredColumn) {
                preferredVisualColumn = -1;
            }
            return;
        }
        extras = List.of();
        placeCaret(pos, select, resetPreferredColumn);
    }

    private Extra clamped(Extra extra) {
        var selection = extra.selection();
        return new Extra(new Selection(document.clamp(selection.anchor()), document.clamp(selection.caret())), extra.preferred());
    }

    private Selection selection() {
        return new Selection(anchor, caret);
    }

    /**
     * Every caret with what it selects, the first the one scrolled to and completed at.
     */
    List<Selection> selections() {
        if (extras.isEmpty()) {
            return List.of(selection());
        }
        var all = new ArrayList<Selection>();
        all.add(selection());
        extras.forEach(extra -> all.add(extra.selection()));
        return all;
    }

    /**
     * Puts carets where the selections are, scrolling to the first; those that meet become one.
     */
    void setSelections(List<Selection> selections) {
        put(selections.stream().map(each -> new Extra(each, -1)).toList());
    }

    private void put(List<Extra> carets) {
        var kept = new ArrayList<Extra>();
        for (var each : carets) {
            kept.add(clamped(each));
        }
        meet(kept);
        var first = kept.getFirst();
        extras = List.copyOf(kept.subList(1, kept.size()));
        for (var extra : extras) {
            folds.reveal(extra.selection().caret().line());
        }
        anchor = first.selection().anchor();
        placeCaret(first.selection().caret(), true, false);
        preferredVisualColumn = first.preferred();
    }

    /**
     * Makes carets at one place, or whose selections overlap, one, where the earlier in the list is.
     */
    private static void meet(List<Extra> carets) {
        if (carets.size() < 2) {
            return;
        }
        var ordered = new ArrayList<>(carets);
        ordered.sort(Comparator.comparing((Extra each) -> each.selection().start()).thenComparing(each -> each.selection().end()));
        for (var i = 1; i < ordered.size(); i++) {
            var before = ordered.get(i - 1);
            var here = ordered.get(i);
            var a = before.selection();
            var b = here.selection();
            var touches = a.end().equals(b.start()) && (a.isEmpty() || b.isEmpty());
            if (!b.start().isBefore(a.end()) && !touches) {
                continue;
            }
            var start = Pos.min(a.start(), b.start());
            var end = Pos.max(a.end(), b.end());
            var backwards = a.isEmpty() ? b.caret().isBefore(b.anchor()) : a.caret().isBefore(a.anchor());
            var both = new Extra(backwards ? new Selection(end, start) : new Selection(start, end), before.preferred());
            var place = Math.min(carets.indexOf(before), carets.indexOf(here));
            carets.remove(here);
            carets.remove(before);
            carets.add(Math.min(place, carets.size()), both);
            ordered.set(i, both);
        }
    }

    /**
     * Runs a command that moves the caret at every one.
     */
    private void eachCaret(Runnable command) {
        if (extras.isEmpty()) {
            command.run();
            return;
        }
        var all = new ArrayList<Extra>();
        all.add(new Extra(selection(), preferredVisualColumn));
        all.addAll(extras);
        var moved = new ArrayList<Extra>();
        stepping = true;
        try {
            for (var each : all) {
                anchor = each.selection().anchor();
                caret = each.selection().caret();
                preferredVisualColumn = each.preferred();
                command.run();
                moved.add(new Extra(selection(), preferredVisualColumn));
            }
        } finally {
            stepping = false;
        }
        put(moved);
    }

    /**
     * Makes the change a function gives for each caret, null for none, as one step that undo takes back, and puts each caret
     * after its new text. {@code typed} when it is a character typed.
     */
    private void editEach(Function<Selection, Document.Change> edit, boolean typed) {
        if (!editable) {
            return;
        }
        if (extras.isEmpty()) {
            var change = edit.apply(selection());
            if (change != null) {
                moveCaret(document.replace(change.start(), change.end(), change.text(), caret), false);
            }
            return;
        }
        var carets = selections();
        var changes = new ArrayList<Document.Change>();
        for (var each : carets) {
            changes.add(edit.apply(each));
        }
        setSelections(document.replaceEach(carets, changes, typed));
    }

    /**
     * Says something in the status bar.
     */
    void showMessage(String text) {
        host.showMessage(text);
    }

    /**
     * The commands on lines, several carets and code around the caret.
     */
    CaretCommands commands() {
        return commands;
    }

    /**
     * Puts a live template in place of some text, and starts filling it in.
     */
    void fillIn(Pos from, Pos to, LiveTemplate.Filled filled) {
        endTemplate();
        template = TemplateSession.start(this, from, to, filled);
    }

    private void endTemplate() {
        if (template != null) {
            template.stop();
            template = null;
        }
    }

    /**
     * Hands a key to the live template being filled in: Tab and Enter go to its next place, Shift+Tab to the one before, and
     * Escape leaves it. Returns whether it took the key.
     */
    private boolean templateKey(KeyEvent event) {
        if (template == null) {
            return false;
        }
        if (!template.holds(caret)) {
            endTemplate();
            return false;
        }
        var modifiers = event.getModifiersEx();
        var code = event.getKeyCode();
        if ((code == KeyEvent.VK_TAB) && (modifiers == InputEvent.SHIFT_DOWN_MASK)) {
            template.previous();
            return true;
        }
        if ((modifiers == 0) && ((code == KeyEvent.VK_TAB) || (code == KeyEvent.VK_ENTER))) {
            if (!template.next()) {
                template = null;
            }
            return true;
        }
        if ((modifiers == 0) && (code == KeyEvent.VK_ESCAPE)) {
            endTemplate();
            setSelections(List.of(Selection.at(caret)));
            return true;
        }
        return false;
    }

    private void placeCaret(Pos pos, boolean select, boolean resetPreferredColumn) {
        caret = document.clamp(pos);
        bracketsStale = true;
        var unfolded = folds.reveal(caret.line());
        if (shownEnd(caret.line()).isBefore(caret)) {
            // Among what a folded import hides.
            unfolded |= folds.unfold(caret.line());
        }
        if (unfolded) {
            foldsChanged();
        }
        if (!select) {
            anchor = caret;
        }
        if (resetPreferredColumn) {
            preferredVisualColumn = -1;
        }
        caretOn = true;
        if (hasFocus()) {
            caretTimer.restart();
        }
        scrollToCaret();
        repaint();
        if (gutter != null) {
            gutter.repaint();
        }
        if ((completedParenthesis != null) && (caret.line() != completedParenthesis.line())) {
            completedParenthesis = null;
        }
        updateCompletion();
        updateParameters();
        host.caretMoved(this);
    }

    private void repaintCaret() {
        if (!extras.isEmpty()) {
            repaint();
            return;
        }
        repaint(Math.round(xFor(caret)) - 1, topOf(caret.line()), 4, lineHeight);
    }

    private void moveHorizontal(int direction, boolean select) {
        if (hasSelection() && !select) {
            moveCaret((direction < 0) ? selectionStart() : selectionEnd(), false);
            return;
        }
        var line = caret.line();
        var column = caret.column() + direction;
        if (column < 0) {
            var previous = folds.previousShown(line);
            if (previous < 0) {
                return;
            }
            moveCaret(shownEnd(previous), select);
            return;
        }
        if (column > shownText(line).length()) {
            var next = folds.nextShown(line);
            if (next >= document.lineCount()) {
                return;
            }
            moveCaret(new Pos(next, 0), select);
            return;
        }
        moveCaret(new Pos(line, column), select);
    }

    private void moveVertical(int lines, boolean select) {
        if (preferredVisualColumn < 0) {
            preferredVisualColumn = visualColumn(document.line(caret.line()), caret.column());
        }
        var row = Math.max(0, Math.min(folds.rowCount() - 1, folds.rowOf(caret.line()) + lines));
        var target = folds.lineAtRow(row);
        var column = columnForVisual(shownText(target), preferredVisualColumn);
        moveCaret(new Pos(target, column), select, false);
    }

    /**
     * Adds a caret on the row above or below the last one added, at its column.
     */
    void cloneCaret(int rows) {
        var row = folds.rowOf(caret.line()) + rows;
        if ((row < 0) || (row >= folds.rowCount())) {
            return;
        }
        var visual = (preferredVisualColumn < 0) ? visualColumn(document.line(caret.line()), caret.column()) : preferredVisualColumn;
        var line = folds.lineAtRow(row);
        var added = new ArrayList<Extra>();
        added.add(new Extra(Selection.at(new Pos(line, columnForVisual(shownText(line), visual))), visual));
        added.add(new Extra(selection(), preferredVisualColumn));
        added.addAll(extras);
        put(added);
    }

    /**
     * Selects the columns between two points on every line between them, as a drag with Ctrl, Alt and Shift does; lines too
     * short to reach them only where there is no other.
     */
    private void selectColumns(Point from, Point to) {
        var first = lineAtY(from.y);
        var last = lineAtY(to.y);
        var left = Math.max(0, Math.round((from.x - LEFT_PADDING) / advance));
        var right = Math.max(0, Math.round((to.x - LEFT_PADDING) / advance));
        var reached = new ArrayList<Selection>();
        var all = new ArrayList<Selection>();
        var step = (last < first) ? -1 : 1;
        for (var row = folds.rowOf(first); ; row += step) {
            var line = folds.lineAtRow(row);
            var text = shownText(line);
            var selection = new Selection(new Pos(line, columnForVisual(text, left)), new Pos(line, columnForVisual(text, right)));
            all.add(selection);
            if (visualColumn(text, text.length()) >= Math.min(left, right)) {
                reached.add(selection);
            }
            if (row == folds.rowOf(last)) {
                break;
            }
        }
        setSelections((reached.isEmpty() ? all : reached).reversed());
    }

    private void movePage(int direction, boolean select) {
        var lines = Math.max(1, (getVisibleRect().height / lineHeight) - 1);
        moveVertical(direction * lines, select);
    }

    private void moveWord(int direction, boolean select) {
        var line = caret.line();
        var text = shownText(line);
        var i = caret.column();
        if (direction < 0) {
            if (i == 0) {
                moveHorizontal(-1, select);
                return;
            }
            while ((i > 0) && Character.isWhitespace(text.charAt(i - 1))) {
                i--;
            }
            if (i > 0) {
                var word = isWordChar(text.charAt(i - 1));
                while ((i > 0) && !Character.isWhitespace(text.charAt(i - 1)) && (isWordChar(text.charAt(i - 1)) == word)) {
                    i--;
                }
            }
        } else {
            if (i == text.length()) {
                moveHorizontal(1, select);
                return;
            }
            while ((i < text.length()) && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            if (i < text.length()) {
                var word = isWordChar(text.charAt(i));
                while ((i < text.length()) && !Character.isWhitespace(text.charAt(i)) && (isWordChar(text.charAt(i)) == word)) {
                    i++;
                }
            }
        }
        moveCaret(new Pos(line, i), select);
    }

    private static boolean isWordChar(char c) {
        return Character.isJavaIdentifierPart(c);
    }

    /**
     * Moves to the first non-blank character of the line, or to its start when already there.
     */
    private void moveHome(boolean select) {
        var text = document.line(caret.line());
        var firstNonBlank = 0;
        while ((firstNonBlank < text.length()) && Character.isWhitespace(text.charAt(firstNonBlank))) {
            firstNonBlank++;
        }
        var column = (caret.column() == firstNonBlank) ? 0 : firstNonBlank;
        moveCaret(new Pos(caret.line(), column), select);
    }

    private void moveEnd(boolean select) {
        moveCaret(shownEnd(caret.line()), select);
    }

    private void selectWord(Pos pos) {
        var text = document.line(pos.line());
        var start = Math.min(pos.column(), text.length());
        var end = start;
        while ((start > 0) && isWordChar(text.charAt(start - 1))) {
            start--;
        }
        while ((end < text.length()) && isWordChar(text.charAt(end))) {
            end++;
        }
        anchor = new Pos(pos.line(), start);
        moveCaret(new Pos(pos.line(), end), true);
    }

    private void selectLine(Pos pos) {
        anchor = new Pos(pos.line(), 0);
        if (pos.line() < document.lineCount() - 1) {
            moveCaret(new Pos(pos.line() + 1, 0), true);
        } else {
            moveCaret(new Pos(pos.line(), document.line(pos.line()).length()), true);
        }
    }

    private void selectAll() {
        anchor = new Pos(0, 0);
        moveCaret(document.end(), true);
    }

    private void replaceSelection(String text) {
        editEach(each -> new Document.Change(each.start(), each.end(), text), false);
    }

    private void type(String text) {
        editEach(each -> new Document.Change(each.start(), each.end(), text), true);
    }

    private void backspace() {
        editEach(this::before, false);
    }

    /**
     * Takes away what is selected, else the character before the caret; null at the start of the file.
     */
    private Document.Change before(Selection at) {
        if (!at.isEmpty()) {
            return new Document.Change(at.start(), at.end(), "");
        }
        var pos = at.caret();
        if (pos.column() > 0) {
            return new Document.Change(new Pos(pos.line(), pos.column() - 1), pos, "");
        }
        if (pos.line() == 0) {
            return null;
        }
        return new Document.Change(new Pos(pos.line() - 1, document.line(pos.line() - 1).length()), pos, "");
    }

    private void delete() {
        editEach(this::after, false);
    }

    /**
     * Takes away what is selected, else the character after the caret; null at the end of the file.
     */
    private Document.Change after(Selection at) {
        if (!at.isEmpty()) {
            return new Document.Change(at.start(), at.end(), "");
        }
        var pos = at.caret();
        if (pos.column() < document.line(pos.line()).length()) {
            return new Document.Change(pos, new Pos(pos.line(), pos.column() + 1), "");
        }
        return (pos.line() < document.lineCount() - 1) ? new Document.Change(pos, new Pos(pos.line() + 1, 0), "") : null;
    }

    private void newline() {
        editEach(each -> new Document.Change(each.start(), each.end(), lineBreak(each.caret())), false);
    }

    /**
     * A line break with the indentation of the line it breaks, one more level after an opening bracket.
     */
    private String lineBreak(Pos at) {
        var text = document.line(at.line());
        var indentEnd = 0;
        while ((indentEnd < text.length()) && (indentEnd < at.column()) && Character.isWhitespace(text.charAt(indentEnd))) {
            indentEnd++;
        }
        var indent = text.substring(0, indentEnd);
        var before = text.substring(0, Math.min(at.column(), text.length())).stripTrailing();
        var opensBlock = before.endsWith("{") ||
            before.endsWith("(") ||
            before.endsWith("[") ||
            (before.endsWith(":") && highlighter.language().name().equals("Python"));
        return "\n" + indent + (opensBlock ? " ".repeat(TAB_SIZE) : "");
    }

    /**
     * Starts a line below the caret's, wherever on it the caret is.
     */
    private void startNewLine() {
        eachCaret(() -> moveCaret(new Pos(caret.line(), document.line(caret.line()).length()), false));
        newline();
    }

    /**
     * Starts a line above the caret's, indented as it is.
     */
    private void startNewLineBefore() {
        if (!editable) {
            return;
        }
        eachCaret(() -> moveCaret(new Pos(caret.line(), 0), false));
        editEach(each -> {
            var text = document.line(each.caret().line());
            var indent = text.substring(0, text.length() - text.stripLeading().length());
            return new Document.Change(each.caret(), each.caret(), indent + "\n");
        }, false);
        eachCaret(() -> moveCaret(new Pos(caret.line() - 1, document.line(caret.line() - 1).length()), false));
    }

    private void tab() {
        if (commands.expandTemplate()) {
            return;
        }
        if (selections().stream().anyMatch(each -> each.start().line() != each.end().line())) {
            indentLines(1);
            return;
        }
        editEach(each -> {
            var visual = visualColumn(document.line(each.caret().line()), each.caret().column());
            return new Document.Change(each.start(), each.end(), " ".repeat(TAB_SIZE - (visual % TAB_SIZE)));
        }, false);
    }

    /**
     * Indents (direction 1) or unindents (direction -1) the lines of the selection, or the caret's line, as one edit.
     */
    private void indentLines(int direction) {
        if (!editable) {
            return;
        }
        if (!extras.isEmpty()) {
            commands.indentLines(direction);
            return;
        }
        var hadSelection = hasSelection();
        var firstLine = selectionStart().line();
        var lastLine = selectionEnd().line();
        if (hadSelection && (selectionEnd().column() == 0) && (lastLine > firstLine)) {
            lastLine--;
        }
        var oldCaretLine = document.line(caret.line());
        var text = new StringBuilder();
        for (var line = firstLine; line <= lastLine; line++) {
            if (line > firstLine) {
                text.append('\n');
            }
            text.append(indented(document.line(line), direction));
        }
        var end = new Pos(lastLine, document.line(lastLine).length());
        var newEnd = document.replace(new Pos(firstLine, 0), end, text.toString(), caret);
        if (hadSelection) {
            anchor = new Pos(firstLine, 0);
            moveCaret(newEnd, true);
        } else {
            var shift = document.line(caret.line()).length() - oldCaretLine.length();
            moveCaret(new Pos(caret.line(), Math.max(0, caret.column() + shift)), false);
        }
    }

    static String indented(String line, int direction) {
        if (direction > 0) {
            return " ".repeat(TAB_SIZE) + line;
        }
        if (line.startsWith("\t")) {
            return line.substring(1);
        }
        var spaces = 0;
        while ((spaces < TAB_SIZE) && (spaces < line.length()) && (line.charAt(spaces) == ' ')) {
            spaces++;
        }
        return line.substring(spaces);
    }

    /**
     * The selected text, else the name at the caret, else null: what Evaluate Expression starts from.
     */
    String selectedTextOrWord() {
        if (hasSelection()) {
            return document.text(selectionStart(), selectionEnd());
        }
        var word = highlighter.nameAt(caret);
        return (word == null) ? null : word.text();
    }

    /**
     * Copies the selection, or the caret's whole line when nothing is selected; cutting removes it too.
     */
    private void copy(boolean cut) {
        var clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
        if (!extras.isEmpty()) {
            var ordered = new ArrayList<>(selections());
            ordered.sort(Comparator.comparing(Selection::start));
            var selected = ordered.stream().filter(each -> !each.isEmpty()).map(each -> document.text(each.start(), each.end())).toList();
            var lines = ordered.stream().map(each -> document.line(each.caret().line())).toList();
            clipboard.setContents(new StringSelection(String.join("\n", selected.isEmpty() ? lines : selected)), null);
            if (cut && selected.isEmpty()) {
                commands.deleteLines();
            } else if (cut) {
                editEach(each -> each.isEmpty() ? null : new Document.Change(each.start(), each.end(), ""), false);
            }
            return;
        }
        if (hasSelection()) {
            clipboard.setContents(new StringSelection(document.text(selectionStart(), selectionEnd())), null);
            if (cut) {
                replaceSelection("");
            }
            return;
        }
        var line = caret.line();
        clipboard.setContents(new StringSelection(document.line(line) + "\n"), null);
        if (!cut || !editable) {
            return;
        }
        Pos start;
        Pos end;
        if (line < document.lineCount() - 1) {
            start = new Pos(line, 0);
            end = new Pos(line + 1, 0);
        } else if (line > 0) {
            start = new Pos(line - 1, document.line(line - 1).length());
            end = new Pos(line, document.line(line).length());
        } else {
            start = new Pos(0, 0);
            end = new Pos(0, document.line(0).length());
        }
        moveCaret(document.replace(start, end, "", caret), false);
    }

    private void paste() {
        try {
            var text = (String) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            pasteText(text);
        } catch (UnsupportedFlavorException | IOException | IllegalStateException _) {
            Toolkit.getDefaultToolkit().beep();
        }
    }

    /**
     * Pastes at every caret: a line each, from the first caret down, when there are as many lines as carets, else all of it.
     */
    private void pasteText(String text) {
        var lines = Document.splitLines(text.endsWith("\n") ? text.substring(0, text.length() - 1) : text);
        if (extras.isEmpty() || (lines.size() != extras.size() + 1)) {
            replaceSelection(text);
            return;
        }
        var ordered = new ArrayList<>(selections());
        ordered.sort(Comparator.comparing(Selection::start));
        editEach(each -> new Document.Change(each.start(), each.end(), lines.get(ordered.indexOf(each))), false);
    }

    private void undo() {
        if (!editable) {
            return;
        }
        restore(document.undo());
    }

    /**
     * Puts the caret back where it was, or every caret there was.
     */
    private void restore(Pos pos) {
        if (pos == null) {
            return;
        }
        if (document.restored() != null) {
            setSelections(document.restored());
        } else {
            moveCaret(pos, false);
        }
    }

    private void redo() {
        if (!editable) {
            return;
        }
        restore(document.redo());
    }

    private void installKeyBindings() {
        bind(IdeAction.LEFT, () -> eachCaret(() -> moveHorizontal(-1, false)));
        bind(IdeAction.LEFT_SELECTING, () -> eachCaret(() -> moveHorizontal(-1, true)));
        bind(IdeAction.RIGHT, () -> eachCaret(() -> moveHorizontal(1, false)));
        bind(IdeAction.RIGHT_SELECTING, () -> eachCaret(() -> moveHorizontal(1, true)));
        bind(IdeAction.WORD_LEFT, () -> eachCaret(() -> moveWord(-1, false)));
        bind(IdeAction.WORD_LEFT_SELECTING, () -> eachCaret(() -> moveWord(-1, true)));
        bind(IdeAction.WORD_RIGHT, () -> eachCaret(() -> moveWord(1, false)));
        bind(IdeAction.WORD_RIGHT_SELECTING, () -> eachCaret(() -> moveWord(1, true)));
        bind(IdeAction.UP, () -> eachCaret(() -> moveVertical(-1, false)));
        bind(IdeAction.UP_SELECTING, () -> eachCaret(() -> moveVertical(-1, true)));
        bind(IdeAction.DOWN, () -> eachCaret(() -> moveVertical(1, false)));
        bind(IdeAction.DOWN_SELECTING, () -> eachCaret(() -> moveVertical(1, true)));
        bind(IdeAction.PAGE_UP, () -> movePage(-1, false));
        bind(IdeAction.PAGE_UP_SELECTING, () -> movePage(-1, true));
        bind(IdeAction.PAGE_DOWN, () -> movePage(1, false));
        bind(IdeAction.PAGE_DOWN_SELECTING, () -> movePage(1, true));
        bind(IdeAction.LINE_START, () -> eachCaret(() -> moveHome(false)));
        bind(IdeAction.LINE_START_SELECTING, () -> eachCaret(() -> moveHome(true)));
        bind(IdeAction.LINE_END, () -> eachCaret(() -> moveEnd(false)));
        bind(IdeAction.LINE_END_SELECTING, () -> eachCaret(() -> moveEnd(true)));
        bind(IdeAction.DOCUMENT_START, () -> moveCaret(new Pos(0, 0), false));
        bind(IdeAction.DOCUMENT_START_SELECTING, () -> moveCaret(new Pos(0, 0), true));
        bind(IdeAction.DOCUMENT_END, () -> moveCaret(document.end(), false));
        bind(IdeAction.DOCUMENT_END_SELECTING, () -> moveCaret(document.end(), true));
        bind(IdeAction.BACKSPACE, this::backspace);
        bind(IdeAction.DELETE, this::delete);
        bind(IdeAction.NEW_LINE, this::newline);
        bind(IdeAction.INDENT, this::tab);
        bind(IdeAction.UNINDENT, () -> indentLines(-1));
        bind(IdeAction.START_NEW_LINE, this::startNewLine);
        bind(IdeAction.START_NEW_LINE_BEFORE, this::startNewLineBefore);
        bind(IdeAction.DUPLICATE, commands::duplicate);
        bind(IdeAction.DELETE_LINE, commands::deleteLines);
        bind(IdeAction.JOIN_LINES, commands::joinLines);
        bind(IdeAction.MOVE_LINE_UP, () -> commands.moveLines(false));
        bind(IdeAction.MOVE_LINE_DOWN, () -> commands.moveLines(true));
        bind(IdeAction.MOVE_STATEMENT_UP, () -> commands.moveStatement(false));
        bind(IdeAction.MOVE_STATEMENT_DOWN, () -> commands.moveStatement(true));
        bind(IdeAction.EXTEND_SELECTION, commands::extendSelection);
        bind(IdeAction.SHRINK_SELECTION, commands::shrinkSelection);
        bind(IdeAction.SELECT_NEXT_OCCURRENCE, commands::selectNextOccurrence);
        bind(IdeAction.UNSELECT_OCCURRENCE, commands::unselectOccurrence);
        bind(IdeAction.SELECT_ALL_OCCURRENCES, commands::selectAllOccurrences);
        bind(IdeAction.CARET_PER_LINE, commands::caretPerLine);
        bind(IdeAction.CLONE_CARET_ABOVE, () -> cloneCaret(-1));
        bind(IdeAction.CLONE_CARET_BELOW, () -> cloneCaret(1));
        bind(IdeAction.INSERT_LIVE_TEMPLATE, commands::chooseTemplate);
        bind(IdeAction.SURROUND_WITH, commands::surround);
        bind(IdeAction.SELECT_ALL, this::selectAll);
        bind(IdeAction.COPY, () -> copy(false));
        bind(IdeAction.CUT, () -> copy(true));
        bind(IdeAction.PASTE, this::paste);
        bind(IdeAction.UNDO, this::undo);
        bind(IdeAction.REDO, this::redo);
        bind(IdeAction.TOGGLE_LINE_COMMENT, this::toggleLineComment);
        bind(IdeAction.MATCHING_BRACKET, this::goToMatchingBracket);
        bind(IdeAction.FOLD, this::foldAtCaret);
        bind(IdeAction.UNFOLD, this::unfoldAtCaret);
        bind(IdeAction.FOLD_ALL, this::foldAll);
        bind(IdeAction.UNFOLD_ALL, this::unfoldAll);
        bind(IdeAction.NEXT_PROBLEM, this::goToNextProblem);
        bind(IdeAction.PREVIOUS_PROBLEM, this::goToPreviousProblem);
        bind(IdeAction.COMPLETE, () -> host.complete(this, true));
        bind(IdeAction.PARAMETER_INFO, () -> host.parameterInfo(this, true));
        bind(IdeAction.QUICK_DOCUMENTATION, this::quickDocumentation);
        bind(IdeAction.SHOW_CONTEXT_MENU, this::contextMenuAtCaret);
        bind(IdeAction.SHOW_CONTEXT_ACTIONS, () -> host.showContextActions(this));
        Keymap.follow(this, this::applyKeymap);
    }

    private void bind(IdeAction action, Runnable run) {
        getActionMap().put(action.id(), new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                run.run();
            }
        });
        boundActions.add(action);
    }

    /**
     * Binds the editor's actions to their keys in the keymap in use.
     */
    private void applyKeymap() {
        var inputs = getInputMap(WHEN_FOCUSED);
        inputs.clear();
        for (var action : boundActions) {
            for (var key : Keymap.current().keys(action)) {
                inputs.put(key, action.id());
            }
        }
    }

    private void installListeners() {
        addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent event) {
                var c = event.getKeyChar();
                var modifiers = event.getModifiersEx();
                var command = ((modifiers & InputEvent.META_DOWN_MASK) != 0) ||
                    (((modifiers & InputEvent.CTRL_DOWN_MASK) != 0) && ((modifiers & InputEvent.ALT_DOWN_MASK) == 0));
                if ((c == KeyEvent.CHAR_UNDEFINED) || (c < ' ') || (c == 0x7F) || command) {
                    return;
                }
                if ((c == ')') && extras.isEmpty() && stepsOverParenthesis()) {
                    completedParenthesis = null;
                    moveCaret(new Pos(caret.line(), caret.column() + 1), false);
                    return;
                }
                type(String.valueOf(c));
                if ((c == '.') && editable) {
                    host.complete(CodeEditor.this, false);
                }
                if (((c == '(') || (c == ',')) && editable && CodeStyles.insight().parametersAsTyped()) {
                    parameterTimer.restart();
                }
            }

            @Override
            public void keyPressed(KeyEvent event) {
                if (completionKey(event) || documentationKey(event) || templateKey(event)) {
                    event.consume();
                    return;
                }
                if ((event.getKeyCode() == KeyEvent.VK_ESCAPE) && showsParameters()) {
                    hideParameters();
                    event.consume();
                    return;
                }
                if ((event.getKeyCode() == KeyEvent.VK_ESCAPE) && (event.getModifiersEx() == 0) && !extras.isEmpty()) {
                    setSelections(List.of(selection()));
                    event.consume();
                    return;
                }
                if (isMenuKey(event) && (lastMouse != null)) {
                    updateLink(lastMouse, true);
                }
            }

            @Override
            public void keyReleased(KeyEvent event) {
                if (isMenuKey(event)) {
                    clearLink();
                }
            }
        });
        var mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                requestFocusInWindow();
                hideDocumentation();
                if (event.isPopupTrigger()) {
                    contextMenu(event.getPoint());
                    return;
                }
                addingCaret = false;
                columnFrom = isColumnGesture(event) ? event.getPoint() : null;
                if (columnFrom != null) {
                    moveCaret(posAt(columnFrom), false);
                    return;
                }
                if (!SwingUtilities.isLeftMouseButton(event)) {
                    return;
                }
                if (isCaretGesture(event)) {
                    addOrRemoveCaret(posAt(event.getPoint()));
                    return;
                }
                var bulbAt = bulbBounds();
                if ((bulbAt != null) && bulbAt.contains(event.getPoint())) {
                    showContextActions();
                    return;
                }
                var pos = posAt(event.getPoint());
                if (folds.isFolded(pos.line()) && placeholder(pos.line(), shownText(pos.line())).contains(event.getPoint())) {
                    folds.unfold(pos.line());
                    foldsChanged();
                    return;
                }
                if (isNavigationGesture(event)) {
                    updateLink(event.getPoint(), true);
                    if (link != null) {
                        var target = new Pos(link.line(), link.start());
                        moveCaret(pos, false);
                        clearLink();
                        host.navigate(CodeEditor.this, target, event.getPoint());
                        return;
                    }
                }
                switch (event.getClickCount()) {
                    case 2 -> selectWord(pos);
                    case 3 -> selectLine(pos);
                    default -> moveCaret(pos, event.isShiftDown());
                }
            }

            /**
             * Windows asks for a context menu when the button is let go, macOS and Linux when it is pressed.
             */
            @Override
            public void mouseReleased(MouseEvent event) {
                if (event.isPopupTrigger()) {
                    contextMenu(event.getPoint());
                }
            }

            @Override
            public void mouseDragged(MouseEvent event) {
                if (columnFrom != null) {
                    selectColumns(columnFrom, event.getPoint());
                } else if (addingCaret) {
                    var dragged = new ArrayList<>(selections());
                    dragged.set(0, new Selection(anchor, posAt(event.getPoint())));
                    setSelections(dragged);
                } else if (SwingUtilities.isLeftMouseButton(event)) {
                    moveCaret(posAt(event.getPoint()), true);
                }
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                lastMouse = event.getPoint();
                updateLink(event.getPoint(), isNavigationGesture(event));
                hoverMoved();
            }

            @Override
            public void mouseExited(MouseEvent event) {
                lastMouse = null;
                hoverTimer.stop();
                clearLink();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
                caretOn = true;
                caretTimer.restart();
                repaintCaret();
            }

            @Override
            public void focusLost(FocusEvent event) {
                caretTimer.stop();
                hideCompletions();
                hideParameters();
                hideDocumentation();
                clearLink();
                repaintCaret();
            }
        });
    }

    /**
     * Puts the caret where the mouse asked for a context menu, unless that is inside the selection, which is kept as
     * IntelliJ keeps it, and has the host show the menu there.
     */
    private void contextMenu(Point point) {
        var pos = posAt(point);
        if (!hasSelection() || pos.isBefore(selectionStart()) || selectionEnd().isBefore(pos)) {
            moveCaret(pos, false);
        }
        clearLink();
        host.showContextMenu(this, point);
    }

    /**
     * Shows the context menu for the context menu key, just below the caret.
     */
    private void contextMenuAtCaret() {
        var point = pointAt(caret);
        point.translate(0, lineHeight / 2);
        host.showContextMenu(this, point);
    }

    /**
     * Alt+Shift+click, which adds a caret, or takes away the one there.
     */
    private static boolean isCaretGesture(MouseEvent event) {
        return event.isAltDown() && event.isShiftDown() && !event.isControlDown() && !event.isMetaDown();
    }

    /**
     * A drag with Ctrl, Alt and Shift, or with Alt, Shift and the middle button, which selects columns.
     */
    private static boolean isColumnGesture(MouseEvent event) {
        if (!event.isAltDown() || !event.isShiftDown()) {
            return false;
        }
        return SwingUtilities.isMiddleMouseButton(event) || (event.isControlDown() && SwingUtilities.isLeftMouseButton(event));
    }

    private void addOrRemoveCaret(Pos pos) {
        var carets = new ArrayList<>(selections());
        if ((carets.size() > 1) && carets.removeIf(each -> each.caret().equals(pos))) {
            setSelections(carets);
            return;
        }
        carets.addFirst(Selection.at(pos));
        setSelections(carets);
        addingCaret = true;
    }

    private static boolean isNavigationGesture(MouseEvent event) {
        return (event.getModifiersEx() & MENU_MASK) != 0;
    }

    private static boolean isMenuKey(KeyEvent event) {
        var code = event.getKeyCode();
        if (MENU_MASK == InputEvent.META_DOWN_MASK) {
            return code == KeyEvent.VK_META;
        }
        return code == KeyEvent.VK_CONTROL;
    }

    /**
     * Underlines the name under the mouse while Ctrl (Cmd on macOS) is held, if it can be navigated to.
     */
    private void updateLink(Point point, boolean active) {
        Link newLink = null;
        if (active) {
            var pos = charAt(point);
            var word = (pos == null) ? null : highlighter.nameAt(pos);
            if ((word != null) && host.canNavigate(this, new Pos(word.line(), word.start()))) {
                newLink = new Link(word.line(), word.start(), word.end());
            }
        }
        if (Objects.equals(newLink, link)) {
            return;
        }
        link = newLink;
        setCursor(Cursor.getPredefinedCursor((link != null) ? Cursor.HAND_CURSOR : Cursor.TEXT_CURSOR));
        repaint();
    }

    private void clearLink() {
        updateLink(null, false);
    }

    @Override
    public Dimension getPreferredSize() {
        var width = (int) Math.ceil(LEFT_PADDING + ((maxVisualColumns + EXTRA_COLUMNS) * advance));
        var height = (folds.rowCount() + EXTRA_LINES) * lineHeight;
        return new Dimension(width, height);
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
        if (orientation == SwingConstants.VERTICAL) {
            return lineHeight;
        }
        return Math.max(1, Math.round(advance * 4));
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
        if (orientation == SwingConstants.VERTICAL) {
            return Math.max(lineHeight, visibleRect.height - lineHeight);
        }
        return Math.max(1, visibleRect.width - Math.round(advance * 8));
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return (getParent() instanceof JViewport viewport) && (viewport.getWidth() > getPreferredSize().width);
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return (getParent() instanceof JViewport viewport) && (viewport.getHeight() > getPreferredSize().height);
    }
}
