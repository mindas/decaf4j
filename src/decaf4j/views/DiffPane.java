package decaf4j.views;

import decaf4j.models.Document;
import decaf4j.models.Pos;
import decaf4j.syntax.Highlighter;
import decaf4j.syntax.Language;
import decaf4j.views.ColorScheme.Key;
import java.awt.Dimension;
import java.awt.Point;
import java.nio.file.Path;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;

/**
 * One text of a diff or merge: a code editor with line numbers in a scroll pane, and a title to put above it. The two
 * are separate components, so a window can line the scroll panes up with the connectors between them.
 */
final class DiffPane {

    private final CodeEditor editor;
    private final Gutter gutter;
    private final JScrollPane scrollPane;
    private final JLabel title;

    DiffPane(String titleText, String tooltip, Document document, Path path, boolean editable) {
        editor = new CodeEditor(document, new Highlighter(document, Language.forFile(path)), new NoHost());
        editor.setEditable(editable);
        gutter = new Gutter(editor);
        editor.setGutter(gutter);
        scrollPane = new JScrollPane(editor);
        scrollPane.setRowHeaderView(gutter);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        Theme.follow(scrollPane, () -> {
            scrollPane.getViewport().setBackground(Theme.color(Key.BACKGROUND));
            scrollPane.getRowHeader().setBackground(Theme.color(Key.BACKGROUND));
        });
        // A small preferred size, so that panes share the window's width equally whatever their longest lines.
        scrollPane.setPreferredSize(new Dimension(200, 200));
        title = new JLabel(titleText);
        title.setToolTipText(tooltip);
        title.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
    }

    CodeEditor editor() {
        return editor;
    }

    /**
     * Stops following the document, for a window that closes while the document stays, as a file's open in a tab does.
     */
    void detach() {
        editor.detach();
        gutter.detach();
    }

    JScrollPane scrollPane() {
        return scrollPane;
    }

    JLabel title() {
        return title;
    }

    JViewport viewport() {
        return scrollPane.getViewport();
    }

    int lineHeight() {
        return editor.lineHeight();
    }

    /**
     * The y coordinate of the top of a line, measured from the top of the visible area.
     */
    int visibleY(int line) {
        return (line * lineHeight()) - viewport().getViewPosition().y;
    }

    /**
     * The (fractional) line in the middle of the visible area.
     */
    double middleLine() {
        var viewport = viewport();
        return (viewport.getViewPosition().y + (viewport.getExtentSize().height / 2.0)) / lineHeight();
    }

    /**
     * Scrolls so that a (fractional) line is in the middle of the visible area, as far as the text allows.
     */
    void centerOn(double line) {
        var viewport = viewport();
        var extent = viewport.getExtentSize().height;
        var y = (int) Math.round((line * lineHeight()) - (extent / 2.0));
        var maxY = Math.max(0, viewport.getViewSize().height - extent);
        viewport.setViewPosition(new Point(viewport.getViewPosition().x, Math.max(0, Math.min(maxY, y))));
    }

    /**
     * Shows a line a third of the way down the visible area and puts the caret on it.
     */
    void reveal(int line) {
        var extent = viewport().getExtentSize().height;
        centerOn(line + ((extent / 6.0) / lineHeight()));
        editor.moveCaretTo(new Pos(line, 0));
    }

    /**
     * Diff panes do not navigate to declarations.
     */
    private static final class NoHost implements CodeEditor.Host {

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
