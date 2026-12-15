package decaf4j.database;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits SQL text into tokens, knowing a dialect's strings, quoted names and comments, so that what is inside them is
 * never taken for code: a {@code ;} in a string does not end a statement, nor is a {@code ?} in a comment a parameter.
 * Text that does not end (a string left open) runs to the end as one token.
 */
public final class SqlLexer {

    public enum Type {
        WORD,
        QUOTED_NAME,
        STRING,
        NUMBER,
        COMMENT,
        SPACE,
        SYMBOL,

        /**
         * A parameter: {@code ?}, or a name after a colon, as {@code :id}.
         */
        PARAMETER
    }

    public value record Token(Type type, int start, int end, String text) {

        public boolean is(Type wanted) {
            return type == wanted;
        }

        /**
         * Whether it is a word, ignoring case.
         */
        public boolean isWord(String word) {
            return (type == Type.WORD) && text.equalsIgnoreCase(word);
        }

        /**
         * Whether it counts as code: not space or a comment.
         */
        public boolean isCode() {
            return (type != Type.SPACE) && (type != Type.COMMENT);
        }

        /**
         * A name's own text: a quoted name without its quotes.
         */
        public String name() {
            if ((type != Type.QUOTED_NAME) || (text.length() < 2)) {
                return text;
            }
            var quote = text.charAt(0);
            var inner = text.substring(1, text.length() - ((text.charAt(text.length() - 1) == quote) ? 1 : 0));
            return inner.replace(String.valueOf(quote) + quote, String.valueOf(quote));
        }
    }

    private final String text;
    private final Dialect dialect;
    private int at;

    private SqlLexer(String text, Dialect dialect) {
        this.text = text;
        this.dialect = dialect;
    }

    /**
     * The tokens of {@code text}, every character in one of them.
     */
    public static List<Token> lex(String text, Dialect dialect) {
        return new SqlLexer(text, dialect).all();
    }

    private List<Token> all() {
        var tokens = new ArrayList<Token>();
        while (at < text.length()) {
            var start = at;
            var type = next();
            tokens.add(new Token(type, start, at, text.substring(start, at)));
        }
        return tokens;
    }

    private Type next() {
        var c = text.charAt(at);
        if (Character.isWhitespace(c)) {
            while ((at < text.length()) && Character.isWhitespace(text.charAt(at))) {
                at++;
            }
            return Type.SPACE;
        }
        if (c == '-' && peek(1) == '-') {
            return lineComment();
        }
        if ((c == '#') && dialect.hashComments()) {
            return lineComment();
        }
        if ((c == '/') && (peek(1) == '*')) {
            return blockComment();
        }
        if (c == '\'') {
            quoted('\'', dialect.backslashEscapes());
            return Type.STRING;
        }
        if (((c == 'E') || (c == 'e')) && (peek(1) == '\'') && (dialect == Dialect.POSTGRESQL)) {
            at++;
            quoted('\'', true);
            return Type.STRING;
        }
        if (c == '"') {
            quoted('"', dialect.doubleQuotedStrings() && dialect.backslashEscapes());
            return dialect.doubleQuotedStrings() ? Type.STRING : Type.QUOTED_NAME;
        }
        if ((c == '`') && dialect.isMySqlFamily()) {
            quoted('`', false);
            return Type.QUOTED_NAME;
        }
        if ((c == '[') && (dialect == Dialect.GENERIC)) {
            var close = text.indexOf(']', at);
            at = (close < 0) ? text.length() : close + 1;
            return Type.QUOTED_NAME;
        }
        if ((c == '$') && dialect.dollarQuotes()) {
            var tag = dollarTag();
            if (tag != null) {
                var close = text.indexOf(tag, at + tag.length());
                at = (close < 0) ? text.length() : close + tag.length();
                return Type.STRING;
            }
        }
        if (Character.isDigit(c) || ((c == '.') && Character.isDigit(peek(1)))) {
            return number();
        }
        if (Character.isLetter(c) || (c == '_')) {
            while ((at < text.length()) && isWordPart(text.charAt(at))) {
                at++;
            }
            return Type.WORD;
        }
        if (c == '?') {
            // PostgreSQL's JSON operators ?| and ?& are not parameters; nor is ? there when written ??.
            if ((peek(1) == '|') || (peek(1) == '&') || (peek(1) == '?')) {
                at += 2;
                return Type.SYMBOL;
            }
            at++;
            return Type.PARAMETER;
        }
        if (c == ':') {
            if ((peek(1) == ':') || (peek(1) == '=')) {
                at += 2;
                return Type.SYMBOL;
            }
            var before = (at > 0) ? text.charAt(at - 1) : ' ';
            if ((Character.isLetter(peek(1)) || (peek(1) == '_')) && !isWordPart(before) && (before != ':')) {
                at++;
                while ((at < text.length()) && isWordPart(text.charAt(at))) {
                    at++;
                }
                return Type.PARAMETER;
            }
        }
        at++;
        return Type.SYMBOL;
    }

    private char peek(int ahead) {
        return (at + ahead < text.length()) ? text.charAt(at + ahead) : '\0';
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || (c == '_') || (c == '$');
    }

    private Type lineComment() {
        var end = text.indexOf('\n', at);
        at = (end < 0) ? text.length() : end;
        return Type.COMMENT;
    }

    private Type blockComment() {
        var depth = 0;
        while (at < text.length()) {
            if ((text.charAt(at) == '/') && (peek(1) == '*')) {
                depth = dialect.nestedComments() ? depth + 1 : 1;
                at += 2;
            } else if ((text.charAt(at) == '*') && (peek(1) == '/')) {
                at += 2;
                depth--;
                if (depth == 0) {
                    break;
                }
            } else {
                at++;
            }
        }
        return Type.COMMENT;
    }

    /**
     * Steps over a quoted run, the quote doubled inside it standing for itself, and with {@code backslash} a backslash
     * escaping the next character.
     */
    private void quoted(char quote, boolean backslash) {
        at++;
        while (at < text.length()) {
            var c = text.charAt(at);
            if (backslash && (c == '\\')) {
                at += 2;
                continue;
            }
            if (c == quote) {
                if (peek(1) == quote) {
                    at += 2;
                    continue;
                }
                at++;
                return;
            }
            at++;
        }
        at = text.length();
    }

    /**
     * The dollar-quote tag starting here, as {@code $$} or {@code $body$}, or null when this {@code $} starts none (as
     * the {@code $1} of a parameter).
     */
    private String dollarTag() {
        var end = at + 1;
        while ((end < text.length()) && (Character.isLetterOrDigit(text.charAt(end)) || (text.charAt(end) == '_'))) {
            end++;
        }
        if ((end >= text.length()) || (text.charAt(end) != '$')) {
            return null;
        }
        if ((end > at + 1) && Character.isDigit(text.charAt(at + 1))) {
            return null;
        }
        return text.substring(at, end + 1);
    }

    private Type number() {
        while ((at < text.length()) && (Character.isLetterOrDigit(text.charAt(at)) || (text.charAt(at) == '.'))) {
            var c = text.charAt(at);
            at++;
            if (((c == 'e') || (c == 'E')) && ((peek(0) == '+') || (peek(0) == '-'))) {
                at++;
            }
        }
        return Type.NUMBER;
    }
}
