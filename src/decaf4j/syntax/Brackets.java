package decaf4j.syntax;

import decaf4j.models.Document;
import decaf4j.models.Pos;
import java.util.Arrays;

/**
 * Bracket matching: the bracket beside the caret and the one that pairs with it. Only brackets that are code count;
 * those in strings and comments are skipped, as the highlighter's tokens tell (in plain text every bracket counts).
 * Brackets pair by kind: counting nested pairs of the same kind, a {@code (} pairs with the {@code )} that closes it,
 * whatever other brackets stand between.
 */
public final class Brackets {

    /**
     * What the caret's bracket pairs with.
     */
    public sealed interface Match permits Matched, Unmatched {
    }

    /**
     * The bracket beside the caret, and the one it pairs with.
     */
    public value record Matched(Pos bracket, Pos partner) implements Match {
    }

    /**
     * A bracket beside the caret that nothing pairs with: an opening one never closed, or a closing one never opened.
     */
    public value record Unmatched(Pos bracket) implements Match {
    }

    private static final String OPENING = "([{";
    private static final String CLOSING = ")]}";

    /**
     * How far to look for a partner, in lines: beyond, the bracket is taken as neither matched nor unmatched.
     */
    private static final int MAX_LINES = 20_000;

    private static final int[] NONE = new int[0];

    private Brackets() {
    }

    /**
     * The bracket just after the caret, else the one just before it, and what pairs with it; null when no bracket that
     * is code stands beside the caret, or its partner is too far away to look for.
     */
    public static Match at(Highlighter highlighter, Document document, Pos caret) {
        var line = caret.line();
        if ((line < 0) || (line >= document.lineCount())) {
            return null;
        }
        var columns = columns(highlighter, document, line);
        for (var column : new int[] {caret.column(), caret.column() - 1}) {
            if (contains(columns, column)) {
                return match(highlighter, document, new Pos(line, column));
            }
        }
        return null;
    }

    private static Match match(Highlighter highlighter, Document document, Pos bracket) {
        var c = document.line(bracket.line()).charAt(bracket.column());
        var opening = OPENING.indexOf(c) >= 0;
        var open = opening ? c : OPENING.charAt(CLOSING.indexOf(c));
        var close = opening ? CLOSING.charAt(OPENING.indexOf(c)) : c;
        var step = opening ? 1 : -1;
        var depth = 0;
        var limit = Math.max(0, bracket.line() - MAX_LINES);
        var end = Math.min(document.lineCount() - 1, bracket.line() + MAX_LINES);
        for (var line = bracket.line(); (line >= limit) && (line <= end); line += step) {
            var text = document.line(line);
            var columns = columns(highlighter, document, line);
            for (var i = 0; i < columns.length; i++) {
                var column = columns[opening ? i : (columns.length - 1 - i)];
                var before = (line == bracket.line()) && ((column - bracket.column()) * step <= 0);
                if (before) {
                    continue;
                }
                var here = text.charAt(column);
                if (here == (opening ? open : close)) {
                    depth++;
                } else if (here == (opening ? close : open)) {
                    if (depth == 0) {
                        return new Matched(bracket, new Pos(line, column));
                    }
                    depth--;
                }
            }
        }
        var searchedAll = opening ? (end == document.lineCount() - 1) : (limit == 0);
        return searchedAll ? new Unmatched(bracket) : null;
    }

    /**
     * The columns of a line's brackets that are code, in order.
     */
    static int[] columns(Highlighter highlighter, Document document, int line) {
        var text = document.line(line);
        var found = new int[8];
        var count = 0;
        if (highlighter.language().isPlain()) {
            for (var column = 0; column < text.length(); column++) {
                if (isBracket(text.charAt(column))) {
                    found = add(found, count++, column);
                }
            }
        } else {
            var tokens = highlighter.tokens(line);
            for (var i = 0; i < tokens.length; i += 3) {
                if (tokens[i + 2] != Lexer.PUNCTUATION) {
                    continue;
                }
                for (var column = tokens[i]; column < tokens[i + 1]; column++) {
                    if (isBracket(text.charAt(column))) {
                        found = add(found, count++, column);
                    }
                }
            }
        }
        return (count == 0) ? NONE : Arrays.copyOf(found, count);
    }

    private static int[] add(int[] found, int index, int column) {
        var room = (index < found.length) ? found : Arrays.copyOf(found, found.length * 2);
        room[index] = column;
        return room;
    }

    static boolean isOpening(char c) {
        return OPENING.indexOf(c) >= 0;
    }

    private static boolean isBracket(char c) {
        return (OPENING.indexOf(c) >= 0) || (CLOSING.indexOf(c) >= 0);
    }

    private static boolean contains(int[] columns, int column) {
        for (var each : columns) {
            if (each == column) {
                return true;
            }
        }
        return false;
    }
}
