package decaf4j.syntax;

import java.util.Arrays;
import java.util.Locale;

/**
 * Splits one line into highlighted tokens. Each line is lexed on its own, given the state the previous line ended in
 * (inside a block comment or text block, or not), so an edit only re-lexes the lines whose state changes.
 */
public final class Lexer {

    public static final int PLAIN = 0;
    public static final int KEYWORD = 1;
    public static final int TYPE = 2;
    public static final int METHOD = 3;
    public static final int STRING = 4;
    public static final int NUMBER = 5;
    public static final int COMMENT = 6;
    public static final int DOC_COMMENT = 7;
    public static final int ANNOTATION = 8;
    public static final int IDENTIFIER = 9;
    public static final int PUNCTUATION = 10;

    public static final int NORMAL = 0;
    public static final int IN_BLOCK_COMMENT = 1;
    public static final int IN_DOC_COMMENT = 2;
    public static final int IN_TEXT_BLOCK = 3;

    private static final int[] NO_TOKENS = new int[0];

    /**
     * The line's tokens as (start, end, style) triples, and the state the line ends in.
     */
    public value record Result(int[] tokens, int endState) {
    }

    private Lexer() {
    }

    public static boolean isName(int style) {
        return (style == TYPE) || (style == METHOD) || (style == IDENTIFIER);
    }

    public static Result lexLine(String text, int startState, Language language) {
        var length = text.length();
        if (language.isPlain()) {
            return new Result((length == 0) ? NO_TOKENS : new int[] {0, length, PLAIN}, NORMAL);
        }
        var tokens = new TokenBuffer();
        var state = startState;
        var i = 0;
        if ((state == IN_BLOCK_COMMENT) || (state == IN_DOC_COMMENT)) {
            var style = (state == IN_DOC_COMMENT) ? DOC_COMMENT : COMMENT;
            var end = text.indexOf("*/");
            if (end < 0) {
                tokens.add(0, length, style);
                return tokens.result(state);
            }
            tokens.add(0, end + 2, style);
            i = end + 2;
            state = NORMAL;
        } else if (state == IN_TEXT_BLOCK) {
            var end = textBlockEnd(text, 0);
            if (end < 0) {
                tokens.add(0, length, STRING);
                return tokens.result(state);
            }
            tokens.add(0, end, STRING);
            i = end;
            state = NORMAL;
        }
        while (i < length) {
            var c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if ((language.lineComment() != null) && text.startsWith(language.lineComment(), i)) {
                tokens.add(i, length, COMMENT);
                break;
            }
            if (language.has(Language.BLOCK_COMMENTS) && text.startsWith("/*", i)) {
                var doc = language.has(Language.DOC_COMMENTS) && text.startsWith("/**", i) && !text.startsWith("/**/", i);
                var style = doc ? DOC_COMMENT : COMMENT;
                var end = text.indexOf("*/", i + 2);
                if (end < 0) {
                    tokens.add(i, length, style);
                    state = doc ? IN_DOC_COMMENT : IN_BLOCK_COMMENT;
                    break;
                }
                tokens.add(i, end + 2, style);
                i = end + 2;
                continue;
            }
            if (language.has(Language.TEXT_BLOCKS) && text.startsWith("\"\"\"", i)) {
                var end = textBlockEnd(text, i + 3);
                if (end < 0) {
                    tokens.add(i, length, STRING);
                    state = IN_TEXT_BLOCK;
                    break;
                }
                tokens.add(i, end, STRING);
                i = end;
                continue;
            }
            if ((c == '"') || (c == '\'') || ((c == '`') && language.has(Language.BACKTICK_STRINGS))) {
                var end = quoteEnd(text, i + 1, c);
                if ((end < 0) && (c == '\'')) {
                    // A lone quote, such as a Rust lifetime: not a string.
                    tokens.add(i, i + 1, PUNCTUATION);
                    i++;
                    continue;
                }
                var stop = (end < 0) ? length : end;
                tokens.add(i, stop, STRING);
                i = stop;
                continue;
            }
            if (Character.isDigit(c)) {
                var j = i + 1;
                while ((j < length) && isNumberPart(text, j)) {
                    j++;
                }
                tokens.add(i, j, NUMBER);
                i = j;
                continue;
            }
            if ((c == '@') && (i + 1 < length) && Character.isJavaIdentifierStart(text.charAt(i + 1))) {
                var j = i + 1;
                while ((j < length) && (Character.isJavaIdentifierPart(text.charAt(j)) || (text.charAt(j) == '.'))) {
                    j++;
                }
                tokens.add(i, j, ANNOTATION);
                i = j;
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                var j = i + 1;
                while ((j < length) && Character.isJavaIdentifierPart(text.charAt(j))) {
                    j++;
                }
                tokens.add(i, j, nameStyle(text, i, j, language));
                i = j;
                continue;
            }
            tokens.add(i, i + 1, PUNCTUATION);
            i++;
        }
        return tokens.result(state);
    }

    private static int nameStyle(String text, int start, int end, Language language) {
        var word = text.substring(start, end);
        var key = language.has(Language.IGNORE_CASE) ? word.toLowerCase(Locale.ROOT) : word;
        if (language.keywords().contains(key)) {
            return KEYWORD;
        }
        var next = end;
        while ((next < text.length()) && (text.charAt(next) == ' ')) {
            next++;
        }
        if ((next < text.length()) && (text.charAt(next) == '(')) {
            return METHOD;
        }
        if (Character.isUpperCase(word.charAt(0))) {
            return TYPE;
        }
        return IDENTIFIER;
    }

    private static boolean isNumberPart(String text, int index) {
        var c = text.charAt(index);
        if (Character.isLetterOrDigit(c) || (c == '_')) {
            return true;
        }
        return (c == '.') && (index + 1 < text.length()) && Character.isDigit(text.charAt(index + 1));
    }

    /**
     * Returns the index just past the closing quote, or -1 when the string is not closed on this line.
     */
    private static int quoteEnd(String text, int from, char quote) {
        var j = from;
        while (j < text.length()) {
            var c = text.charAt(j);
            if (c == '\\') {
                j += 2;
                continue;
            }
            if (c == quote) {
                return j + 1;
            }
            j++;
        }
        return -1;
    }

    private static int textBlockEnd(String text, int from) {
        var j = from;
        while (j < text.length()) {
            if (text.charAt(j) == '\\') {
                j += 2;
                continue;
            }
            if (text.startsWith("\"\"\"", j)) {
                return j + 3;
            }
            j++;
        }
        return -1;
    }

    private static final class TokenBuffer {

        private int[] data = new int[48];
        private int size;

        void add(int start, int end, int style) {
            if (size + 3 > data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = start;
            data[size++] = end;
            data[size++] = style;
        }

        Result result(int state) {
            return new Result((size == 0) ? NO_TOKENS : Arrays.copyOf(data, size), state);
        }
    }
}
