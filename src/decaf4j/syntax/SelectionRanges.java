package decaf4j.syntax;

import decaf4j.models.Document;
import decaf4j.models.Pos;
import decaf4j.models.Selection;
import java.util.ArrayList;
import java.util.List;

/**
 * What Extend Selection may select next, in any language, by its tokens: the word at the caret, a string's text and then
 * the string, a comment, what is between brackets and then the brackets too, the lines, and the whole file.
 */
public final class SelectionRanges {

    /**
     * How far from the selection brackets are looked for.
     */
    private static final int MAX_LINES = 5000;

    private SelectionRanges() {
    }

    /**
     * The smallest of {@code ranges} that holds the selection and more; the selection itself when none does.
     */
    public static Selection next(Selection selection, List<Selection> ranges, Document document) {
        Selection best = null;
        for (var range : ranges) {
            var holds = (range.start().compareTo(selection.start()) <= 0) && (selection.end().compareTo(range.end()) <= 0);
            var more = !range.start().equals(selection.start()) || !range.end().equals(selection.end());
            if (holds && more && ((best == null) || isWithin(range, best))) {
                best = range;
            }
        }
        return (best == null) ? selection : new Selection(document.clamp(best.start()), document.clamp(best.end()));
    }

    /**
     * Whether a range is the smaller one: inside the other, or, where they only overlap, starting later.
     */
    private static boolean isWithin(Selection one, Selection other) {
        var inside = (other.start().compareTo(one.start()) <= 0) && (one.end().compareTo(other.end()) <= 0);
        var outside = (one.start().compareTo(other.start()) <= 0) && (other.end().compareTo(one.end()) <= 0);
        return inside || (!outside && other.start().isBefore(one.start()));
    }

    /**
     * What there is to select around a selection. With {@code byLines}, whole lines too, for a language whose statements
     * are not known.
     */
    public static List<Selection> around(Highlighter highlighter, Document document, Selection selection, boolean byLines) {
        var found = new ArrayList<Selection>();
        words(highlighter, document, selection, found);
        brackets(highlighter, document, selection, found);
        if (byLines) {
            var first = selection.start().line();
            var last = selection.end().line();
            var text = document.line(first);
            var indent = text.length() - text.stripLeading().length();
            found.add(new Selection(new Pos(first, indent), new Pos(last, document.line(last).stripTrailing().length())));
            var after = (last + 1 < document.lineCount()) ? new Pos(last + 1, 0) : document.end();
            found.add(new Selection(new Pos(first, 0), after));
        }
        found.add(new Selection(new Pos(0, 0), document.end()));
        return found;
    }

    private static void words(Highlighter highlighter, Document document, Selection selection, List<Selection> found) {
        var line = selection.start().line();
        if (line != selection.end().line()) {
            return;
        }
        var text = document.line(line);
        var start = selection.start().column();
        var end = start;
        while ((start > 0) && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        while ((end < text.length()) && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        if (end > start) {
            found.add(range(line, start, end));
        }
        var tokens = highlighter.tokens(line);
        for (var i = 0; i < tokens.length; i += 3) {
            var from = tokens[i];
            var to = tokens[i + 1];
            var style = tokens[i + 2];
            if ((style == Lexer.STRING) && (to - from >= 2)) {
                found.add(range(line, from, to));
                var quoted = (text.charAt(from) == text.charAt(to - 1)) && !Character.isJavaIdentifierPart(text.charAt(from));
                if (quoted) {
                    found.add(range(line, from + 1, to - 1));
                }
            } else if ((style == Lexer.COMMENT) || (style == Lexer.DOC_COMMENT)) {
                found.add(range(line, from, to));
            }
        }
    }

    private static Selection range(int line, int start, int end) {
        return new Selection(new Pos(line, start), new Pos(line, end));
    }

    /**
     * The brackets around the selection, one pair in another, each without and with them.
     */
    private static void brackets(Highlighter highlighter, Document document, Selection selection, List<Selection> found) {
        var close = new ArrayList<Pos>();
        var depth = 0;
        for (var line = selection.end().line(); line < Math.min(document.lineCount(), selection.end().line() + MAX_LINES); line++) {
            for (var column : Brackets.columns(highlighter, document, line)) {
                if ((line == selection.end().line()) && (column < selection.end().column())) {
                    continue;
                }
                if (Brackets.isOpening(document.line(line).charAt(column))) {
                    depth++;
                } else if (depth > 0) {
                    depth--;
                } else {
                    close.add(new Pos(line, column));
                }
            }
        }
        depth = 0;
        var index = 0;
        var top = Math.max(0, selection.start().line() - MAX_LINES);
        for (var line = selection.start().line(); (line >= top) && (index < close.size()); line--) {
            var columns = Brackets.columns(highlighter, document, line);
            for (var i = columns.length - 1; (i >= 0) && (index < close.size()); i--) {
                var column = columns[i];
                if ((line == selection.start().line()) && (column >= selection.start().column())) {
                    continue;
                }
                if (!Brackets.isOpening(document.line(line).charAt(column))) {
                    depth++;
                } else if (depth > 0) {
                    depth--;
                } else {
                    pair(document, new Pos(line, column), close.get(index), found);
                    index++;
                }
            }
        }
    }

    private static void pair(Document document, Pos open, Pos close, List<Selection> found) {
        found.add(new Selection(open, new Pos(close.line(), close.column() + 1)));
        var from = new Pos(open.line(), open.column() + 1);
        if (open.line() == close.line()) {
            found.add(new Selection(from, close));
            return;
        }
        // A block's lines, from the first after its brace to the last before the other.
        var opens = document.line(open.line()).substring(from.column()).isBlank();
        var closes = document.line(close.line()).substring(0, close.column()).isBlank();
        if (opens && closes && (close.line() > open.line() + 1)) {
            var first = document.line(open.line() + 1);
            var start = new Pos(open.line() + 1, first.length() - first.stripLeading().length());
            found.add(new Selection(start, new Pos(close.line() - 1, document.line(close.line() - 1).length())));
        } else {
            found.add(new Selection(from, close));
        }
    }
}
