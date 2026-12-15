package decaf4j.debug;

import decaf4j.debug.Expression.ArrayElement;
import decaf4j.debug.Expression.Binary;
import decaf4j.debug.Expression.Call;
import decaf4j.debug.Expression.Conditional;
import decaf4j.debug.Expression.FieldAccess;
import decaf4j.debug.Expression.Literal;
import decaf4j.debug.Expression.Name;
import decaf4j.debug.Expression.This;
import decaf4j.debug.Expression.Unary;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the text of an {@link Expression}: splits it into tokens, then descends through Java's operator precedence.
 */
final class ExpressionParser {

    private ExpressionParser() {
    }

    static Expression parse(String text) {
        var parser = new Parser(Tokens.of(text));
        var expression = parser.conditional();
        parser.expectEnd();
        return expression;
    }

    /**
     * A token: an identifier, a literal's value, or an operator or bracket, with where it starts.
     */
    value record Token(Kind kind, String text, Object value, int at) {

        enum Kind {
            NAME,
            LITERAL,
            SYMBOL,
            END
        }

        boolean is(String symbol) {
            return (kind == Kind.SYMBOL) && text.equals(symbol);
        }
    }

    /**
     * Splits an expression into tokens.
     */
    static final class Tokens {

        private static final List<String> SYMBOLS = List.of(
            "&&",
            "||",
            "==",
            "!=",
            "<=",
            ">=",
            "(",
            ")",
            "[",
            "]",
            ".",
            ",",
            "?",
            ":",
            "!",
            "+",
            "-",
            "*",
            "/",
            "%",
            "<",
            ">"
        );

        private Tokens() {
        }

        static List<Token> of(String text) {
            var tokens = new ArrayList<Token>();
            var i = 0;
            while (i < text.length()) {
                var c = text.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                } else if (Character.isJavaIdentifierStart(c)) {
                    var start = i;
                    while ((i < text.length()) && Character.isJavaIdentifierPart(text.charAt(i))) {
                        i++;
                    }
                    var word = text.substring(start, i);
                    switch (word) {
                        case "true", "false" -> tokens.add(new Token(Token.Kind.LITERAL, word, Boolean.parseBoolean(word), start));
                        case "null" -> tokens.add(new Token(Token.Kind.LITERAL, word, null, start));
                        default -> tokens.add(new Token(Token.Kind.NAME, word, null, start));
                    }
                } else if (Character.isDigit(c) || ((c == '.') && (i + 1 < text.length()) && Character.isDigit(text.charAt(i + 1)))) {
                    i = number(text, i, tokens);
                } else if ((c == '"') || (c == '\'')) {
                    i = quoted(text, i, tokens);
                } else {
                    i = symbol(text, i, tokens);
                }
            }
            tokens.add(new Token(Token.Kind.END, "", null, text.length()));
            return tokens;
        }

        private static int number(String text, int start, List<Token> tokens) {
            var i = start;
            var hex = text.startsWith("0x", i) || text.startsWith("0X", i);
            if (hex) {
                i += 2;
            }
            while ((i < text.length()) && isNumberPart(text, i, hex)) {
                i++;
            }
            var literal = text.substring(start, i).replace("_", "");
            var suffix = (i < text.length()) ? Character.toLowerCase(text.charAt(i)) : ' ';
            try {
                Object value;
                if (suffix == 'l') {
                    i++;
                    value = hex ? Long.parseLong(literal.substring(2), 16) : Long.parseLong(literal);
                } else if ((suffix == 'f') && !hex) {
                    i++;
                    value = Float.parseFloat(literal);
                } else if ((suffix == 'd') && !hex) {
                    i++;
                    value = Double.parseDouble(literal);
                } else if (hex) {
                    value = Integer.parseUnsignedInt(literal.substring(2), 16);
                } else if (literal.contains(".") || literal.contains("e") || literal.contains("E")) {
                    value = Double.parseDouble(literal);
                } else {
                    value = Integer.parseInt(literal);
                }
                tokens.add(new Token(Token.Kind.LITERAL, text.substring(start, i), value, start));
                return i;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Not a number at " + (start + 1) + ": " + text.substring(start, i));
            }
        }

        private static boolean isNumberPart(String text, int i, boolean hex) {
            var c = text.charAt(i);
            if (hex) {
                return (Character.digit(c, 16) >= 0) || (c == '_');
            }
            if ((c == '+') || (c == '-')) {
                var before = Character.toLowerCase(text.charAt(i - 1));
                return before == 'e';
            }
            return Character.isDigit(c) || (c == '.') || (c == '_') || (c == 'e') || (c == 'E');
        }

        private static int quoted(String text, int start, List<Token> tokens) {
            var quote = text.charAt(start);
            var value = new StringBuilder();
            var i = start + 1;
            while (true) {
                if (i >= text.length()) {
                    throw new IllegalArgumentException("The quote at " + (start + 1) + " is not closed");
                }
                var c = text.charAt(i++);
                if (c == quote) {
                    break;
                }
                if (c != '\\') {
                    value.append(c);
                    continue;
                }
                if (i >= text.length()) {
                    throw new IllegalArgumentException("The quote at " + (start + 1) + " is not closed");
                }
                var escaped = text.charAt(i++);
                switch (escaped) {
                    case 'n' -> value.append('\n');
                    case 't' -> value.append('\t');
                    case 'r' -> value.append('\r');
                    case 'b' -> value.append('\b');
                    case 'f' -> value.append('\f');
                    case '0' -> value.append('\0');
                    case 's' -> value.append(' ');
                    case 'u' -> {
                        if (i + 4 > text.length()) {
                            throw new IllegalArgumentException("A \\u escape needs four hex digits, at " + i);
                        }
                        value.append((char) Integer.parseInt(text.substring(i, i + 4), 16));
                        i += 4;
                    }
                    default -> value.append(escaped);
                }
            }
            var literal = text.substring(start, i);
            if (quote == '"') {
                tokens.add(new Token(Token.Kind.LITERAL, literal, value.toString(), start));
            } else if (value.length() == 1) {
                tokens.add(new Token(Token.Kind.LITERAL, literal, value.charAt(0), start));
            } else {
                throw new IllegalArgumentException("A character literal holds one character, at " + (start + 1));
            }
            return i;
        }

        private static int symbol(String text, int start, List<Token> tokens) {
            for (var symbol : SYMBOLS) {
                if (text.startsWith(symbol, start)) {
                    tokens.add(new Token(Token.Kind.SYMBOL, symbol, null, start));
                    return start + symbol.length();
                }
            }
            throw new IllegalArgumentException("Unexpected '" + text.charAt(start) + "' at " + (start + 1));
        }
    }

    /**
     * Recursive descent over the tokens, one method per level of Java's operator precedence.
     */
    static final class Parser {

        private static final List<List<String>> LEVELS = List.of(
            List.of("||"),
            List.of("&&"),
            List.of("==", "!="),
            List.of("<", ">", "<=", ">="),
            List.of("+", "-"),
            List.of("*", "/", "%")
        );

        private final List<Token> tokens;
        private int next;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        Expression conditional() {
            var condition = binary(0);
            if (!peek().is("?")) {
                return condition;
            }
            take();
            var then = conditional();
            expect(":");
            return new Conditional(condition, then, conditional());
        }

        private Expression binary(int level) {
            if (level == LEVELS.size()) {
                return unary();
            }
            var left = binary(level + 1);
            while ((peek().kind() == Token.Kind.SYMBOL) && LEVELS.get(level).contains(peek().text())) {
                var operator = take().text();
                left = new Binary(operator, left, binary(level + 1));
            }
            return left;
        }

        private Expression unary() {
            if (peek().is("!") || peek().is("-") || peek().is("+")) {
                var operator = take().text();
                return new Unary(operator, unary());
            }
            return postfix(primary());
        }

        private Expression primary() {
            var token = take();
            return switch (token.kind()) {
                case LITERAL -> new Literal(token.value());
                case NAME -> {
                    if (token.text().equals("this")) {
                        yield new This();
                    }
                    if (peek().is("(")) {
                        yield new Call(null, token.text(), arguments());
                    }
                    yield new Name(token.text());
                }
                case SYMBOL -> {
                    if (!token.is("(")) {
                        throw unexpected(token);
                    }
                    var inner = conditional();
                    expect(")");
                    yield inner;
                }
                case END -> throw new IllegalArgumentException("The expression ends too early");
            };
        }

        private Expression postfix(Expression start) {
            var expression = start;
            while (true) {
                if (peek().is(".")) {
                    take();
                    var name = take();
                    if (name.kind() != Token.Kind.NAME) {
                        throw unexpected(name);
                    }
                    expression = peek().is("(") ? new Call(expression, name.text(), arguments()) : new FieldAccess(expression, name.text());
                } else if (peek().is("[")) {
                    take();
                    var index = conditional();
                    expect("]");
                    expression = new ArrayElement(expression, index);
                } else {
                    return expression;
                }
            }
        }

        private List<Expression> arguments() {
            expect("(");
            var arguments = new ArrayList<Expression>();
            if (peek().is(")")) {
                take();
                return arguments;
            }
            while (true) {
                arguments.add(conditional());
                if (peek().is(")")) {
                    take();
                    return arguments;
                }
                expect(",");
            }
        }

        void expectEnd() {
            if (peek().kind() != Token.Kind.END) {
                throw unexpected(peek());
            }
        }

        private void expect(String symbol) {
            var token = take();
            if (!token.is(symbol)) {
                throw new IllegalArgumentException("Expected '" + symbol + "' at " + (token.at() + 1) + describe(token));
            }
        }

        private Token peek() {
            return tokens.get(next);
        }

        private Token take() {
            var token = tokens.get(next);
            if (token.kind() != Token.Kind.END) {
                next++;
            }
            return token;
        }

        private static IllegalArgumentException unexpected(Token token) {
            if (token.kind() == Token.Kind.END) {
                return new IllegalArgumentException("The expression ends too early");
            }
            return new IllegalArgumentException("Unexpected '" + token.text() + "' at " + (token.at() + 1));
        }

        private static String describe(Token token) {
            return (token.kind() == Token.Kind.END) ? ", but the expression ends" : ", found '" + token.text() + "'";
        }
    }
}
