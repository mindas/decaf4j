package decaf4j.navigation;

import decaf4j.models.Pos;
import decaf4j.syntax.Language;
import decaf4j.syntax.Lexer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * Finds the declarations in a file from its tokens, without a parser. A name counts as declared when the tokens around
 * it look like a declaration: a declaring keyword before it ({@code class}, {@code def}, {@code val}...), or a type
 * before it and one of {@code ( = ; , ) :} after it. Braces give scopes, so a local variable is only found from inside
 * its block, and a parameter belongs to the body of its method. This is a heuristic for a proof of concept: a real
 * IDE would use a compiler front end or a language server.
 */
public final class Declarations {

    public enum Kind {
        TYPE,
        METHOD,
        VARIABLE
    }

    /**
     * A declared name. Its scope is the block it is visible in, which for a parameter is set when the body opens.
     */
    public static final class Declaration {

        public final String name;
        public final int line;
        public final int column;
        public final Kind kind;
        int scope;

        Declaration(String name, int line, int column, Kind kind, int scope) {
            this.name = name;
            this.line = line;
            this.column = column;
            this.kind = kind;
            this.scope = scope;
        }

        public Pos pos() {
            return new Pos(line, column);
        }
    }

    private static final class Scope {

        final int parent;
        final Pos start;
        final int depth;
        final boolean typeBody;
        Pos end;

        Scope(int parent, Pos start, int depth, boolean typeBody) {
            this.parent = parent;
            this.start = start;
            this.depth = depth;
            this.typeBody = typeBody;
        }
    }

    private value record Token(int line, int column, int style, String text) {
    }

    private static final Set<String> TYPE_KEYWORDS = Set.of(
        "class",
        "interface",
        "enum",
        "record",
        "object",
        "trait",
        "struct",
        "type",
        "typealias"
    );
    private static final Set<String> FUNCTION_KEYWORDS = Set.of("fun", "fn", "def", "func", "function");
    private static final Set<String> VARIABLE_KEYWORDS = Set.of("val", "var", "let", "const");
    private static final Set<String> PRIMITIVE_KEYWORDS = Set.of(
        "boolean",
        "byte",
        "char",
        "short",
        "int",
        "long",
        "float",
        "double",
        "void",
        "bool",
        "string",
        "auto",
        "unsigned",
        "signed"
    );
    private static final int GENERIC_LOOKBACK = 64;

    private final List<Token> tokens;
    private final Language language;
    private final List<Declaration> declarations = new ArrayList<>();
    private final List<Scope> scopes = new ArrayList<>();

    private Declarations(List<Token> tokens, Language language) {
        this.tokens = tokens;
        this.language = language;
    }

    public static Declarations scan(int lineCount, IntFunction<String> lineText, IntFunction<int[]> lineTokens, Language language) {
        var tokens = new ArrayList<Token>();
        for (var line = 0; line < lineCount; line++) {
            var text = lineText.apply(line);
            var styles = lineTokens.apply(line);
            for (var i = 0; i < styles.length; i += 3) {
                var style = styles[i + 2];
                if ((style == Lexer.COMMENT) || (style == Lexer.DOC_COMMENT)) {
                    continue;
                }
                tokens.add(new Token(line, styles[i], style, text.substring(styles[i], styles[i + 1])));
            }
        }
        var result = new Declarations(tokens, language);
        result.run(new Pos(lineCount, 0));
        return result;
    }

    public List<Declaration> all() {
        return declarations;
    }

    public int depth(int scope) {
        return scopes.get(scope).depth;
    }

    /**
     * Tells whether a declaration sits at file level or directly in a type's body, as members do, rather than inside
     * a method.
     */
    public boolean isMember(Declaration declaration) {
        return (declaration.scope == 0) || scopes.get(declaration.scope).typeBody;
    }

    /**
     * Tells whether a declaration is at the top of its file, outside every type and block.
     */
    public boolean isTopLevel(Declaration declaration) {
        return declaration.scope == 0;
    }

    /**
     * Returns the declaration of this name that starts exactly at this position, if any.
     */
    public Declaration declarationAt(String name, Pos pos) {
        for (var declaration : declarations) {
            if (declaration.name.equals(name) && (declaration.line == pos.line()) && (declaration.column == pos.column())) {
                return declaration;
            }
        }
        return null;
    }

    /**
     * Returns the declaration a use of this name at this position most likely refers to: one whose scope encloses the
     * position, the innermost first, then the closest one before the use, then the first one after it.
     */
    public Declaration resolve(String name, Pos pos) {
        var scope = scopeAt(pos);
        Declaration best = null;
        for (var declaration : declarations) {
            if (!declaration.name.equals(name) || !encloses(declaration.scope, scope)) {
                continue;
            }
            if ((best == null) || isBetter(declaration, best, pos)) {
                best = declaration;
            }
        }
        return best;
    }

    /**
     * Returns the declaration of this name closest to the position, ignoring scopes: a last resort.
     */
    public Declaration nearest(String name, Pos pos) {
        Declaration best = null;
        for (var declaration : declarations) {
            if (!declaration.name.equals(name)) {
                continue;
            }
            if ((best == null) || (Math.abs(declaration.line - pos.line()) < Math.abs(best.line - pos.line()))) {
                best = declaration;
            }
        }
        return best;
    }

    private void run(Pos documentEnd) {
        scopes.add(new Scope(-1, new Pos(0, 0), 0, true));
        var stack = new ArrayDeque<Integer>();
        stack.push(0);
        var pending = new ArrayList<Declaration>();
        var parenDepth = 0;
        var paramListDepth = -1;
        var typeBodyNext = false;
        for (var i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.style() == Lexer.PUNCTUATION) {
                switch (token.text().charAt(0)) {
                    case '{' -> {
                        var id = scopes.size();
                        scopes.add(new Scope(stack.peek(), new Pos(token.line(), token.column()), stack.size(), typeBodyNext));
                        stack.push(id);
                        typeBodyNext = false;
                        // Parameters seen since the last statement belong to the block that opens here.
                        for (var declaration : pending) {
                            declaration.scope = id;
                        }
                        pending.clear();
                    }
                    case '}' -> {
                        if (stack.size() > 1) {
                            scopes.get(stack.pop()).end = new Pos(token.line(), token.column() + 1);
                        }
                    }
                    case '(' -> parenDepth++;
                    case ')' -> {
                        parenDepth = Math.max(0, parenDepth - 1);
                        if (parenDepth < paramListDepth) {
                            paramListDepth = -1;
                        }
                    }
                    case ';' -> {
                        if (parenDepth == 0) {
                            pending.clear();
                            typeBodyNext = false;
                        }
                    }
                    default -> {
                    }
                }
                continue;
            }
            if (!Lexer.isName(token.style())) {
                continue;
            }
            var kind = classify(i, parenDepth, paramListDepth);
            if (kind == null) {
                continue;
            }
            var declaration = new Declaration(token.text(), token.line(), token.column(), kind, stack.peek());
            declarations.add(declaration);
            if (parenDepth > 0) {
                pending.add(declaration);
            }
            if ((kind == Kind.METHOD) && isPunct(i + 1, '(')) {
                paramListDepth = parenDepth + 1;
            }
            if (kind == Kind.TYPE) {
                typeBodyNext = true;
            }
        }
        for (var scope : scopes) {
            if (scope.end == null) {
                scope.end = documentEnd;
            }
        }
    }

    private Kind classify(int i, int parenDepth, int paramListDepth) {
        var previous = token(i - 1);
        if ((previous != null) && (previous.style() == Lexer.KEYWORD)) {
            var keyword = previous.text();
            if (TYPE_KEYWORDS.contains(keyword)) {
                return Kind.TYPE;
            }
            if (FUNCTION_KEYWORDS.contains(keyword)) {
                return Kind.METHOD;
            }
            if (VARIABLE_KEYWORDS.contains(keyword)) {
                return Kind.VARIABLE;
            }
            if (PRIMITIVE_KEYWORDS.contains(keyword)) {
                return followerKind(i + 1);
            }
            return null;
        }
        if ((parenDepth > 0) && (isPunct(i - 1, '(') || isPunct(i - 1, ','))) {
            // name: Type, as in Kotlin, Scala, TypeScript and Rust parameters
            if (isPunct(i + 1, ':') && !isPunct(i + 2, ':')) {
                return Kind.VARIABLE;
            }
            // an untyped parameter of a def/fun/function, as in Python and JavaScript
            if ((parenDepth == paramListDepth) && (isPunct(i + 1, ',') || isPunct(i + 1, ')') || isAssignment(i + 1))) {
                return Kind.VARIABLE;
            }
        }
        var typed = ((previous != null) && Lexer.isName(previous.style())) ||
            closesGeneric(i - 1) ||
            closesArray(i - 1);
        if (typed) {
            return followerKind(i + 1);
        }
        if (language.has(Language.ASSIGNMENT_DECLARES) && isFirstOnLine(i) && isAssignment(i + 1)) {
            return Kind.VARIABLE;
        }
        return null;
    }

    private Kind followerKind(int k) {
        if (isPunct(k, '(')) {
            return Kind.METHOD;
        }
        if (isPunct(k, ';') || isPunct(k, ',') || isPunct(k, ')') || isPunct(k, ':') || isAssignment(k)) {
            return Kind.VARIABLE;
        }
        return null;
    }

    /**
     * Tells whether the token at k is the {@code >} closing a type's generic arguments, as in {@code List<String> name}.
     */
    private boolean closesGeneric(int k) {
        if (!isPunct(k, '>')) {
            return false;
        }
        var depth = 0;
        for (var j = k; j >= Math.max(0, k - GENERIC_LOOKBACK); j--) {
            if (isPunct(j, '>')) {
                depth++;
                continue;
            }
            if (isPunct(j, '<')) {
                depth--;
                if (depth == 0) {
                    var before = token(j - 1);
                    return (before != null) && Lexer.isName(before.style());
                }
                continue;
            }
            var style = tokens.get(j).style();
            var allowed = Lexer.isName(style) ||
                (style == Lexer.KEYWORD) ||
                isPunct(j, ',') ||
                isPunct(j, '.') ||
                isPunct(j, '?') ||
                isPunct(j, '[') ||
                isPunct(j, ']') ||
                isPunct(j, '&');
            if (!allowed) {
                return false;
            }
        }
        return false;
    }

    private boolean closesArray(int k) {
        return isPunct(k, ']') && isPunct(k - 1, '[');
    }

    private boolean isAssignment(int k) {
        if (!isPunct(k, '=')) {
            return false;
        }
        var current = tokens.get(k);
        var next = token(k + 1);
        var adjacent = (next != null) && (next.line() == current.line()) && (next.column() == current.column() + 1);
        return !(adjacent && (isPunct(k + 1, '=') || isPunct(k + 1, '>')));
    }

    private boolean isFirstOnLine(int i) {
        return (i == 0) || (tokens.get(i - 1).line() != tokens.get(i).line());
    }

    private boolean isPunct(int k, char c) {
        var token = token(k);
        return (token != null) && (token.style() == Lexer.PUNCTUATION) && (token.text().charAt(0) == c);
    }

    private Token token(int k) {
        return ((k >= 0) && (k < tokens.size())) ? tokens.get(k) : null;
    }

    private int scopeAt(Pos pos) {
        var best = 0;
        for (var id = 1; id < scopes.size(); id++) {
            var scope = scopes.get(id);
            if (pos.isBefore(scope.start)) {
                break;
            }
            if (pos.isBefore(scope.end) && (scope.depth > scopes.get(best).depth)) {
                best = id;
            }
        }
        return best;
    }

    private boolean encloses(int outer, int inner) {
        for (var scope = inner; scope >= 0; scope = scopes.get(scope).parent) {
            if (scope == outer) {
                return true;
            }
        }
        return false;
    }

    private boolean isBetter(Declaration candidate, Declaration best, Pos pos) {
        var candidateDepth = depth(candidate.scope);
        var bestDepth = depth(best.scope);
        if (candidateDepth != bestDepth) {
            return candidateDepth > bestDepth;
        }
        var candidateBefore = candidate.pos().isBefore(pos);
        var bestBefore = best.pos().isBefore(pos);
        if (candidateBefore != bestBefore) {
            return candidateBefore;
        }
        if (candidateBefore) {
            return best.pos().isBefore(candidate.pos());
        }
        return candidate.pos().isBefore(best.pos());
    }
}
