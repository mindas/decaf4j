package decaf4j.views;

import decaf4j.models.Document;
import decaf4j.models.LiveTemplate;
import decaf4j.models.Pos;
import decaf4j.models.Selection;
import java.util.ArrayList;
import java.util.List;

/**
 * A live template being filled in: goes from one of its places to the next, with a caret at every spot a place is at, so
 * that typing fills them all, and follows the text as it is typed. Identity class: it listens to the document.
 */
final class TemplateSession implements Document.Listener {

    private final CodeEditor editor;
    private final List<List<Selection>> places = new ArrayList<>();
    private Selection whole;
    private Pos end;
    private int current = -1;

    private TemplateSession(CodeEditor editor) {
        this.editor = editor;
    }

    /**
     * Puts a template, filled in as it starts, in place of the text from {@code from} to {@code to}, and goes to its first
     * place; returns the session, or null when there is nothing to fill in.
     */
    static TemplateSession start(CodeEditor editor, Pos from, Pos to, LiveTemplate.Filled filled) {
        editor.replace(from, to, filled.text());
        var session = new TemplateSession(editor);
        for (var spots : filled.places()) {
            var list = new ArrayList<Selection>();
            for (var spot : spots) {
                list.add(new Selection(pos(from, filled.text(), spot.start()), pos(from, filled.text(), spot.end())));
            }
            session.places.add(list);
        }
        session.end = pos(from, filled.text(), filled.end());
        session.whole = new Selection(from, pos(from, filled.text(), filled.text().length()));
        if (session.places.isEmpty()) {
            editor.moveCaretTo(session.end);
            return null;
        }
        editor.document().addListener(session);
        session.go(0);
        return session;
    }

    private static Pos pos(Pos from, String text, int offset) {
        var before = text.substring(0, offset);
        var lines = (int) before.chars().filter(c -> c == '\n').count();
        return new Pos(from.line() + lines, (lines == 0) ? from.column() + offset : offset - before.lastIndexOf('\n') - 1);
    }

    /**
     * Whether the caret is still in the template.
     */
    boolean holds(Pos caret) {
        return (whole.start().compareTo(caret) <= 0) && (caret.compareTo(whole.end()) <= 0);
    }

    /**
     * Goes to the next place, or, after the last, to where the template ends; returns whether there is more to fill in.
     */
    boolean next() {
        if (current + 1 < places.size()) {
            go(current + 1);
            return true;
        }
        stop();
        editor.moveCaretTo(editor.document().clamp(end));
        return false;
    }

    void previous() {
        go(Math.max(0, current - 1));
    }

    private void go(int place) {
        current = place;
        editor.setSelections(places.get(place));
    }

    void stop() {
        editor.document().removeListener(this);
    }

    @Override
    public void linesChanged(int firstLine, int removedLines, int insertedLines) {
    }

    /**
     * Keeps the places on their text: a place being filled in takes what is typed at its ends, the others do not.
     */
    @Override
    public void replaced(Pos start, Pos to, Pos newEnd) {
        for (var i = 0; i < places.size(); i++) {
            var takes = i == current;
            places.get(i).replaceAll(spot -> moved(spot, start, to, newEnd, takes));
        }
        whole = moved(whole, start, to, newEnd, true);
        // What is typed right where the template ends goes before its end when that is in a place.
        end = (start.compareTo(end) < 0) || (start.equals(end) && !to.equals(start)) ? after(end, start, to, newEnd) : end;
    }

    private static Selection moved(Selection spot, Pos start, Pos to, Pos newEnd, boolean takes) {
        var from = spot.start();
        var until = spot.end();
        var inside = (from.compareTo(start) <= 0) && (to.compareTo(until) <= 0);
        if (inside && takes) {
            return new Selection(from, after(until, start, to, newEnd));
        }
        if (to.compareTo(from) <= 0) {
            return new Selection(after(from, start, to, newEnd), after(until, start, to, newEnd));
        }
        return (start.compareTo(until) < 0) ? new Selection(from, after(until, start, to, newEnd)) : spot;
    }

    private static Pos after(Pos pos, Pos start, Pos to, Pos newEnd) {
        if (pos.compareTo(start) < 0) {
            return pos;
        }
        if (pos.compareTo(to) < 0) {
            return newEnd;
        }
        if (pos.line() == to.line()) {
            return new Pos(newEnd.line(), newEnd.column() + (pos.column() - to.column()));
        }
        return new Pos(pos.line() + (newEnd.line() - to.line()), pos.column());
    }
}
