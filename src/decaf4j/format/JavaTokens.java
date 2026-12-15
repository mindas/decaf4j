package decaf4j.format;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Splits Java source into its tokens, comments included, and the whitespace between them left out: what Reformat Code
 * moves around, and what it checks it never changed. Text that is not Java (a lone backslash, an unclosed string) still
 * gives tokens, each such character or the rest of its line one, so every character that is not whitespace is in a token.
 */
public final class JavaTokens {

    public enum Kind {
        IDENTIFIER,
        KEYWORD,
        NUMBER,
        STRING,
        CHARACTER,
        TEXT_BLOCK,
        OPERATOR,
        LINE_COMMENT,
        BLOCK_COMMENT,
        DOC_COMMENT,
        OTHER
    }

    /**
     * A token: its kind, where it starts and ends in the source, and its text.
     */
    public value record Token(Kind kind, int start, int end, String text) {

        public boolean isComment() {
            return (kind == Kind.LINE_COMMENT) || (kind == Kind.BLOCK_COMMENT) || (kind == Kind.DOC_COMMENT);
        }

        /**
         * Whether it is a word: a name, a keyword or a literal, which another word next to it would run into.
         */
        public boolean isWord() {
            return (kind == Kind.IDENTIFIER) ||
                (kind == Kind.KEYWORD) ||
                (kind == Kind.NUMBER) ||
                (kind == Kind.STRING) ||
                (kind == Kind.CHARACTER) ||
                (kind == Kind.TEXT_BLOCK);
        }

        public boolean is(String operator) {
            return text.equals(operator) && ((kind == Kind.OPERATOR) || (kind == Kind.KEYWORD) || (kind == Kind.IDENTIFIER));
        }
    }

    /**
     * Java's reserved words, and its literals {@code true}, {@code false} and {@code null}. Contextual keywords such as
     * {@code var}, {@code record} and {@code yield} are names here, as they are names elsewhere.
     */
    public static final Set<String> KEYWORDS = Set.of(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default",
        "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements",
        "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private", "protected", "public",
        "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws",
        "transient", "try", "void", "volatile", "while", "true", "false", "null", "_"
    );

    /**
     * Operators and separators, the longest first, so that each is taken whole.
     */
    private static final List<String> OPERATORS = List.of(
        ">>>=", "<<=", ">>=", ">>>", "...", "->", "::", "++", "--", "&&", "||", "==", "!=", "<=", ">=", "+=", "-=", "*=",
        "/=", "&=", "|=", "^=", "%=", "<<", ">>", "(", ")", "{", "}", "[", "]", ";", ",", ".", "@", "=", ">", "<", "!",
        "~", "?", ":", "+", "-", "*", "/", "&", "|", "^", "%"
    );

    private JavaTokens() {
    }

    public static boolean isWhitespace(char c) {
        return (c == ' ') || (c == '\t') || (c == '\n') || (c == '\r') || (c == '\f');
    }

    public static List<Token> lex(String source) {
        var tokens = new ArrayList<Token>();
        var length = source.length();
        var i = 0;
        while (i < length) {
            var c = source.charAt(i);
            if (isWhitespace(c)) {
                i++;
                continue;
            }
            var start = i;
            Kind kind;
            if (source.startsWith("//", i)) {
                kind = Kind.LINE_COMMENT;
                i = lineEnd(source, i);
            } else if (source.startsWith("/*", i)) {
                kind = (source.startsWith("/**", i) && !source.startsWith("/**/", i)) ? Kind.DOC_COMMENT : Kind.BLOCK_COMMENT;
                var end = source.indexOf("*/", i + 2);
                i = (end < 0) ? length : end + 2;
            } else if (source.startsWith("\"\"\"", i)) {
                kind = Kind.TEXT_BLOCK;
                i = textBlockEnd(source, i + 3);
            } else if (c == '"') {
                kind = Kind.STRING;
                i = quotedEnd(source, i + 1, '"');
            } else if (c == '\'') {
                kind = Kind.CHARACTER;
                i = quotedEnd(source, i + 1, '\'');
            } else if (Character.isDigit(c) || ((c == '.') && (i + 1 < length) && Character.isDigit(source.charAt(i + 1)))) {
                kind = Kind.NUMBER;
                i = numberEnd(source, i);
            } else if (Character.isJavaIdentifierStart(c)) {
                while ((i < length) && Character.isJavaIdentifierPart(source.charAt(i))) {
                    i++;
                }
                kind = KEYWORDS.contains(source.substring(start, i)) ? Kind.KEYWORD : Kind.IDENTIFIER;
            } else {
                var operator = operatorAt(source, i);
                if (operator != null) {
                    kind = Kind.OPERATOR;
                    i += operator.length();
                } else {
                    kind = Kind.OTHER;
                    i++;
                }
            }
            tokens.add(new Token(kind, start, i, source.substring(start, i)));
        }
        return tokens;
    }

    private static String operatorAt(String source, int i) {
        for (var operator : OPERATORS) {
            if (source.startsWith(operator, i)) {
                return operator;
            }
        }
        return null;
    }

    private static int lineEnd(String source, int i) {
        var end = source.indexOf('\n', i);
        if (end < 0) {
            end = source.length();
        }
        // A carriage return before the line break belongs to the break, not to the comment.
        while ((end > i) && (source.charAt(end - 1) == '\r')) {
            end--;
        }
        return end;
    }

    /**
     * The end of a string or character literal starting just before {@code i}: after its closing quote, or at the end of
     * its line when it has none.
     */
    private static int quotedEnd(String source, int i, char quote) {
        var length = source.length();
        while (i < length) {
            var c = source.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            if (c == '\n') {
                return lineEnd(source, i);
            }
            i++;
        }
        return length;
    }

    private static int textBlockEnd(String source, int i) {
        var length = source.length();
        while (i < length) {
            var c = source.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (source.startsWith("\"\"\"", i)) {
                return i + 3;
            }
            i++;
        }
        return length;
    }

    private static int numberEnd(String source, int i) {
        var length = source.length();
        var hex = source.startsWith("0x", i) || source.startsWith("0X", i);
        if (hex) {
            i += 2;
        }
        while (i < length) {
            var c = source.charAt(i);
            var exponent = hex ? ((c == 'p') || (c == 'P')) : ((c == 'e') || (c == 'E'));
            if (exponent && (i + 1 < length) && ((source.charAt(i + 1) == '+') || (source.charAt(i + 1) == '-'))) {
                i += 2;
                continue;
            }
            if (Character.isLetterOrDigit(c) || (c == '_') || ((c == '.') && !source.startsWith("..", i))) {
                i++;
                continue;
            }
            break;
        }
        return i;
    }
}
