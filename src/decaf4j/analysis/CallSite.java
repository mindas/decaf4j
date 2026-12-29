package decaf4j.analysis;

import java.util.ArrayDeque;
import java.util.Set;

/**
 * The call whose arguments a place in a Java file is among, found by its parentheses alone, so it is known while the call
 * is being typed: where its {@code (} is, which argument the place is in, counted from 0, where that argument starts and
 * ends, and where the call's {@code )} is, both -1 when it has none yet. Strings, characters and comments are stepped over.
 */
public value record CallSite(int open, int index, int argumentStart, int argumentEnd, int close) {

    /**
     * What can stand before a {@code (} that is no call's.
     */
    private static final Set<String> KEYWORDS = Set.of(
        "if", "for", "while", "switch", "catch", "synchronized", "try", "return", "throw", "assert", "yield", "case", "else",
        "do", "instanceof"
    );

    /**
     * An open bracket: what it is, where, and how far the list in it has come.
     */
    private static final class Bracket {

        private final char kind;
        private final int at;
        private int commas;
        private int itemStart;

        private Bracket(char kind, int at) {
            this.kind = kind;
            this.at = at;
            itemStart = at + 1;
        }
    }

    /**
     * The innermost call around {@code offset}; null when it is in none, or in a block of code inside one, as a lambda's
     * or an anonymous class's.
     */
    public static CallSite at(String text, int offset) {
        var open = new ArrayDeque<Bracket>();
        // Past the offset when that is in a string or a comment, which is part of its argument.
        var end = scan(text, 0, Math.min(offset, text.length()), open);
        var inside = 0;
        for (var bracket : open) {
            switch (bracket.kind) {
                case '(' -> {
                    if (isCall(text, bracket.at)) {
                        return closed(text, new CallSite(bracket.at, bracket.commas, bracket.itemStart, -1, -1), end, inside);
                    }
                }
                case '{' -> {
                    if (!isArray(text, bracket.at)) {
                        return null;
                    }
                }
                default -> {
                    // Inside an index or type arguments: part of the argument around it.
                }
            }
            inside += (bracket.kind == '<') ? 0 : 1;
        }
        return null;
    }

    /**
     * Goes through the text from {@code from} to {@code to}, keeping the brackets open at the end, innermost first;
     * returns where it stopped, past {@code to} when that is inside a string or a comment.
     */
    private static int scan(String text, int from, int to, ArrayDeque<Bracket> open) {
        var i = from;
        while (i < to) {
            var skipped = skip(text, i);
            if (skipped > i) {
                i = skipped;
                continue;
            }
            var c = text.charAt(i);
            switch (c) {
                case '(', '[', '{' -> open.push(new Bracket(c, i));
                case '<' -> {
                    if (startsTypeArguments(text, i)) {
                        open.push(new Bracket('<', i));
                    }
                }
                case '>' -> {
                    if (!open.isEmpty() && (open.peek().kind == '<') && (text.charAt(i - 1) != '-')) {
                        open.pop();
                    }
                }
                case ')' -> closeTo(open, '(');
                case ']' -> closeTo(open, '[');
                case '}' -> closeTo(open, '{');
                case ';' -> {
                    // A statement's end: parentheses left open before it were never closed.
                    while (!open.isEmpty() && (open.peek().kind != '{') && !isFor(text, open.peek())) {
                        open.pop();
                    }
                }
                case ',' -> {
                    if (!open.isEmpty()) {
                        open.peek().commas++;
                        open.peek().itemStart = i + 1;
                    }
                }
                default -> {
                    // Part of an argument.
                }
            }
            i++;
        }
        return i;
    }

    /**
     * Where a string, a character or a comment that starts at {@code i} ends; {@code i} when none starts there.
     */
    private static int skip(String text, int i) {
        if (text.startsWith("//", i)) {
            var end = text.indexOf('\n', i);
            return (end < 0) ? text.length() + 1 : end;
        }
        if (text.startsWith("/*", i)) {
            var end = text.indexOf("*/", i + 2);
            return (end < 0) ? text.length() + 1 : end + 2;
        }
        if (text.startsWith("\"\"\"", i)) {
            var end = i + 3;
            while ((end < text.length()) && !text.startsWith("\"\"\"", end)) {
                end += (text.charAt(end) == '\\') ? 2 : 1;
            }
            return end + 3;
        }
        var quote = text.charAt(i);
        if ((quote != '"') && (quote != '\'')) {
            return i;
        }
        var end = i + 1;
        while ((end < text.length()) && (text.charAt(end) != quote) && (text.charAt(end) != '\n')) {
            end += (text.charAt(end) == '\\') ? 2 : 1;
        }
        return ((end < text.length()) && (text.charAt(end) == '\n')) ? end : end + 1;
    }

    private static void closeTo(ArrayDeque<Bracket> open, char kind) {
        if (open.stream().noneMatch(bracket -> bracket.kind == kind)) {
            return;
        }
        while (open.pop().kind != kind) {
            // One left open inside it goes with it.
        }
    }

    private static boolean isFor(String text, Bracket bracket) {
        return (bracket.kind == '(') && wordBefore(text, bracket.at).equals("for");
    }

    /**
     * Whether a {@code <} opens type arguments rather than comparing: it follows a type's name or a dot, and a type or a
     * wildcard follows it.
     */
    private static boolean startsTypeArguments(String text, int at) {
        var before = wordBefore(text, at);
        var typed = (!before.isEmpty() && Character.isUpperCase(before.charAt(0))) || ((at > 0) && (text.charAt(at - 1) == '.'));
        var next = at + 1;
        while ((next < text.length()) && Character.isWhitespace(text.charAt(next))) {
            next++;
        }
        if (!typed || (next >= text.length())) {
            return false;
        }
        var c = text.charAt(next);
        return Character.isUpperCase(c) || (c == '?') || (c == '>') || (c == '@') || Character.isLowerCase(c);
    }

    /**
     * Whether a {@code (} is a call's: a name, {@code this}, {@code super} or type arguments come before it.
     */
    private static boolean isCall(String text, int at) {
        var i = at - 1;
        while ((i >= 0) && Character.isWhitespace(text.charAt(i))) {
            i--;
        }
        if (i < 0) {
            return false;
        }
        if (text.charAt(i) == '>') {
            return text.charAt(Math.max(0, i - 1)) != '-';
        }
        var word = wordBefore(text, at);
        return !word.isEmpty() && !KEYWORDS.contains(word);
    }

    /**
     * Whether a brace opens an array's elements: after {@code []}, or another array's brace or comma.
     */
    private static boolean isArray(String text, int at) {
        var i = at - 1;
        while ((i >= 0) && Character.isWhitespace(text.charAt(i))) {
            i--;
        }
        return (i >= 0) && ((text.charAt(i) == ']') || (text.charAt(i) == '{') || (text.charAt(i) == ','));
    }

    private static String wordBefore(String text, int at) {
        var end = at;
        while ((end > 0) && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        var start = end;
        while ((start > 0) && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        return text.substring(start, end);
    }

    /**
     * A call with its argument's end and its {@code )}, looking on from {@code from}, inside {@code inside} brackets of its
     * arguments; without them when the statement or the block ends first.
     */
    private static CallSite closed(String text, CallSite call, int from, int inside) {
        var depth = inside;
        var argumentEnd = -1;
        var i = from;
        while (i < text.length()) {
            var skipped = skip(text, i);
            if (skipped > i) {
                i = skipped;
                continue;
            }
            switch (text.charAt(i)) {
                case '(', '[', '{' -> depth++;
                case ')', ']', '}' -> {
                    if (depth == 0) {
                        if (text.charAt(i) != ')') {
                            return call;
                        }
                        return new CallSite(call.open(), call.index(), call.argumentStart(), (argumentEnd < 0) ? i : argumentEnd, i);
                    }
                    depth--;
                }
                case ',' -> {
                    if ((depth == 0) && (argumentEnd < 0)) {
                        argumentEnd = i;
                    }
                }
                case ';' -> {
                    if (depth == 0) {
                        return call;
                    }
                }
                default -> {
                    // Part of the arguments after.
                }
            }
            i++;
        }
        return call;
    }
}
