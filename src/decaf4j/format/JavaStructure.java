package decaf4j.format;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssertTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.SwitchExpressionTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.SynchronizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import decaf4j.format.JavaTokens.Kind;
import decaf4j.format.JavaTokens.Token;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/**
 * What each token of a Java file is, as javac's parser sees the file: which parentheses are a call's or a declaration's,
 * which braces open a statement block and which an array initializer, which operators are binary, where each member of
 * a class starts, the statements that are bodies without braces, and the lists of arguments and parameters that can be
 * wrapped. The tokens are {@link JavaTokens}' own, so the parser's positions are matched to them; a token the parser
 * says nothing of keeps its defaults, and the formatter then goes by the tokens alone.
 *
 * <p>Identity class: it is built once per run of the formatter and holds that run's arrays.
 */
final class JavaStructure {

    /**
     * What a pair of parentheses is.
     */
    enum Paren {
        GROUP,
        CALL,
        DECLARATION,
        ANNOTATION,
        CAST,
        LAMBDA,
        IF,
        FOR,
        WHILE,
        SWITCH,
        TRY,
        CATCH,
        SYNCHRONIZED
    }

    /**
     * What a pair of braces is.
     */
    enum Brace {
        BLOCK,
        CLASS,
        ANONYMOUS_CLASS,
        METHOD,
        LAMBDA,
        SWITCH,
        SWITCH_EXPRESSION,
        ARRAY_INITIALIZER,
        ANNOTATION_INITIALIZER;

        boolean isInitializer() {
            return (this == ARRAY_INITIALIZER) || (this == ANNOTATION_INITIALIZER);
        }

        /**
         * Whether the braces are part of an expression, which goes on after them: a lambda's body, an anonymous class, a
         * switch expression.
         */
        boolean inExpression() {
            return (this == LAMBDA) || (this == ANONYMOUS_CLASS) || (this == SWITCH_EXPRESSION) || isInitializer();
        }

        boolean isClassBody() {
            return (this == CLASS) || (this == ANONYMOUS_CLASS);
        }
    }

    /**
     * What an operator, or a keyword that joins statements, is.
     */
    enum Role {
        NONE,
        BINARY,
        UNARY,
        POSTFIX,
        TERNARY_QUESTION,
        TERNARY_COLON,
        FOREACH_COLON,
        ASSERT_COLON,
        CASE_COLON,
        LABEL_COLON,
        LAMBDA_ARROW,
        CASE_ARROW,
        CASE_LABEL,
        DO_WHILE,
        TYPE_ARGUMENTS_BEFORE_NAME
    }

    /**
     * What a member of a class, or of the file, is, for the blank lines around it.
     */
    enum Member {
        NONE,
        PACKAGE,
        IMPORT,
        CLASS,
        FIELD,
        METHOD,
        INITIALIZER,
        ENUM_CONSTANT
    }

    /**
     * What a declaration an annotation is on is, for whether the annotation goes on a line of its own.
     */
    enum Annotated {
        NONE,
        CLASS,
        METHOD,
        FIELD
    }

    enum ListKind {
        PARAMETERS,
        CALL_ARGUMENTS
    }

    /**
     * A list that can be wrapped: its parentheses, the first and last token of each of its elements, and for the
     * arguments of a call on the result of another, as in {@code a.b().c(x)}, the dot before the call's name (else -1).
     */
    value record WrapList(ListKind kind, int open, int close, int[] firstTokens, int[] lastTokens, int dot) {
    }

    final List<Token> tokens;
    final Paren[] parens;
    final Brace[] braces;
    final Role[] roles;
    final Member[] members;
    final Annotated[] annotationEnds;
    final int[] match;
    final int[] bodyDepth;
    final boolean[] bodyStarts;
    final boolean[] memberCommas;
    final List<WrapList> lists = new ArrayList<>();

    /**
     * The problem of the first syntax error javac found, or null when it found none.
     */
    String syntaxError;

    /**
     * Whether every bracket has its match.
     */
    boolean balanced = true;

    private final int[] starts;

    private JavaStructure(List<Token> tokens) {
        this.tokens = tokens;
        var n = tokens.size();
        parens = new Paren[n];
        braces = new Brace[n];
        roles = new Role[n];
        members = new Member[n];
        annotationEnds = new Annotated[n];
        Arrays.fill(parens, Paren.GROUP);
        Arrays.fill(braces, Brace.BLOCK);
        Arrays.fill(roles, Role.NONE);
        Arrays.fill(members, Member.NONE);
        Arrays.fill(annotationEnds, Annotated.NONE);
        match = new int[n];
        bodyDepth = new int[n];
        bodyStarts = new boolean[n];
        memberCommas = new boolean[n];
        starts = new int[n];
        for (var i = 0; i < n; i++) {
            starts[i] = tokens.get(i).start();
        }
    }

    /**
     * The structure of {@code source}, whose tokens are {@code tokens}. When javac cannot be had (a JDK without its
     * compiler), only the brackets are matched.
     */
    static JavaStructure of(String source, List<Token> tokens) {
        var structure = new JavaStructure(tokens);
        structure.matchBrackets();
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return structure;
        }
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var file = new SimpleJavaFileObject(URI.create("string:///Formatted.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        var release = String.valueOf(Runtime.version().feature());
        var options = List.of("--enable-preview", "--release", release, "-proc:none");
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, files, diagnostics, options, null, List.of(file));
            CompilationUnitTree unit = null;
            for (var parsed : task.parse()) {
                unit = parsed;
            }
            for (var diagnostic : diagnostics.getDiagnostics()) {
                if ((diagnostic.getKind() == Diagnostic.Kind.ERROR) && (structure.syntaxError == null)) {
                    structure.syntaxError = "line " + diagnostic.getLineNumber() + ": " + diagnostic.getMessage(Locale.ROOT);
                }
            }
            if (unit != null) {
                structure.scan(unit, Trees.instance(task).getSourcePositions());
            }
        } catch (IOException | RuntimeException _) {
            // The parser failed outright: the brackets alone are known.
        }
        structure.finishBodies();
        return structure;
    }

    int size() {
        return tokens.size();
    }

    Token token(int i) {
        return tokens.get(i);
    }

    /**
     * The index of the token starting at {@code pos}, or of the first starting after it; the number of tokens when none
     * does.
     */
    int atOrAfter(int pos) {
        var found = Arrays.binarySearch(starts, pos);
        return (found >= 0) ? found : -found - 1;
    }

    /**
     * The first token that is not a comment at or after {@code pos}; -1 when there is none.
     */
    int codeAtOrAfter(int pos) {
        for (var i = atOrAfter(pos); i < tokens.size(); i++) {
            if (!tokens.get(i).isComment()) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The last token that is not a comment and ends at or before {@code pos}; -1 when there is none.
     */
    int codeEndingBy(int pos) {
        for (var i = atOrAfter(pos) - 1; i >= 0; i--) {
            var token = tokens.get(i);
            if (!token.isComment() && (token.end() <= pos)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The first token at or after {@code from} whose text is {@code text}, outside any brackets opened after
     * {@code from}, and before token {@code limit}; -1 when there is none.
     */
    int find(int from, String text, int limit) {
        var depth = 0;
        for (var i = Math.max(0, from); (i < tokens.size()) && (i < limit); i++) {
            var token = tokens.get(i);
            if (token.kind() != Kind.OPERATOR) {
                continue;
            }
            if ((depth == 0) && token.text().equals(text)) {
                return i;
            }
            switch (token.text()) {
                case "(", "[", "{" -> depth++;
                case ")", "]", "}" -> {
                    if (depth == 0) {
                        return -1;
                    }
                    depth--;
                }
                default -> {
                }
            }
        }
        return -1;
    }

    private void matchBrackets() {
        Arrays.fill(match, -1);
        var open = new ArrayDeque<Integer>();
        for (var i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.kind() != Kind.OPERATOR) {
                continue;
            }
            switch (token.text()) {
                case "(", "[", "{" -> open.push(i);
                case ")", "]", "}" -> {
                    if (open.isEmpty() || !pairs(tokens.get(open.peek()).text(), token.text())) {
                        balanced = false;
                        continue;
                    }
                    var opener = open.pop();
                    match[opener] = i;
                    match[i] = opener;
                }
                default -> {
                }
            }
        }
        if (!open.isEmpty()) {
            balanced = false;
        }
    }

    private static boolean pairs(String open, String close) {
        return switch (open) {
            case "(" -> close.equals(")");
            case "[" -> close.equals("]");
            default -> close.equals("}");
        };
    }

    /**
     * Turns the body ranges marked in {@link #bodyDepth} (+1 at a body's first token, -1 after its last) into how many
     * bodies without braces each token is in.
     */
    private void finishBodies() {
        var depth = 0;
        for (var i = 0; i < bodyDepth.length; i++) {
            depth += bodyDepth[i];
            bodyDepth[i] = depth;
        }
    }

    private void scan(CompilationUnitTree unit, SourcePositions positions) {
        new Scanner(unit, positions).scan(unit, null);
        if (unit.getPackage() != null) {
            markMember(start(unit, positions, unit.getPackage()), Member.PACKAGE);
        }
        for (var importTree : unit.getImports()) {
            markMember(start(unit, positions, importTree), Member.IMPORT);
        }
        for (var type : unit.getTypeDecls()) {
            if (type instanceof ClassTree) {
                markMember(start(unit, positions, type), Member.CLASS);
            }
        }
    }

    private static long start(CompilationUnitTree unit, SourcePositions positions, Tree tree) {
        return positions.getStartPosition(tree);
    }

    private void markMember(long pos, Member member) {
        if (pos < 0) {
            return;
        }
        var i = atOrAfter((int) pos);
        if ((i < tokens.size()) && (tokens.get(i).start() == pos)) {
            members[i] = member;
        }
    }

    /**
     * Walks javac's tree, marking the tokens each kind of tree has.
     */
    private final class Scanner extends TreeScanner<Void, Void> {

        private final CompilationUnitTree unit;
        private final SourcePositions positions;

        /**
         * How many annotations the scan is in, whose array values are annotation initializers.
         */
        private int inAnnotation;

        Scanner(CompilationUnitTree unit, SourcePositions positions) {
            this.unit = unit;
            this.positions = positions;
        }

        private int startOf(Tree tree) {
            return (tree == null) ? -1 : (int) positions.getStartPosition(tree);
        }

        private int endOf(Tree tree) {
            return (tree == null) ? -1 : (int) positions.getEndPosition(tree);
        }

        /**
         * The index of a tree's first token; -1 when the tree has no position.
         */
        private int first(Tree tree) {
            var start = startOf(tree);
            if (start < 0) {
                return -1;
            }
            var i = atOrAfter(start);
            return ((i < tokens.size()) && (tokens.get(i).start() == start)) ? i : -1;
        }

        /**
         * The index of a tree's last token; -1 when the tree has no position.
         */
        private int last(Tree tree) {
            var end = endOf(tree);
            return (end < 0) ? -1 : codeEndingBy(end);
        }

        /**
         * The first token after a tree, which is the operator after an operand; -1 when there is none.
         */
        private int after(Tree tree) {
            var end = endOf(tree);
            return (end < 0) ? -1 : codeAtOrAfter(end);
        }

        private boolean isOperator(int i, String text) {
            return (i >= 0) && (i < tokens.size()) && tokens.get(i).text().equals(text) && (tokens.get(i).kind() == Kind.OPERATOR);
        }

        private void role(int i, Role role, String text) {
            if (isOperator(i, text) || ((i >= 0) && (i < tokens.size()) && tokens.get(i).text().equals(text))) {
                roles[i] = role;
            }
        }

        private void paren(int i, Paren paren) {
            if (isOperator(i, "(")) {
                parens[i] = paren;
                if (match[i] >= 0) {
                    parens[match[i]] = paren;
                }
            }
        }

        private void brace(int i, Brace brace) {
            if (isOperator(i, "{")) {
                braces[i] = brace;
                if (match[i] >= 0) {
                    braces[match[i]] = brace;
                }
            }
        }

        /**
         * Marks the parenthesis after a statement's keyword, as in {@code if (}.
         */
        private void keywordParen(Tree statement, Paren paren) {
            var keyword = first(statement);
            if (keyword >= 0) {
                paren(keyword + 1, paren);
            }
        }

        private void body(StatementTree statement) {
            if ((statement == null) || (statement instanceof BlockTree)) {
                return;
            }
            var from = first(statement);
            var to = last(statement);
            if ((from < 0) || (to < from)) {
                return;
            }
            bodyDepth[from]++;
            if (to + 1 < bodyDepth.length) {
                bodyDepth[to + 1]--;
            }
            bodyStarts[from] = true;
        }

        private void list(ListKind kind, int open, List<? extends Tree> elements) {
            list(kind, open, elements, -1);
        }

        private void list(ListKind kind, int open, List<? extends Tree> elements, int dot) {
            if (!isOperator(open, "(") || (match[open] < 0) || elements.isEmpty()) {
                return;
            }
            var firsts = new int[elements.size()];
            var lasts = new int[elements.size()];
            for (var i = 0; i < elements.size(); i++) {
                firsts[i] = first(elements.get(i));
                lasts[i] = last(elements.get(i));
                if ((firsts[i] < 0) || (lasts[i] < firsts[i])) {
                    return;
                }
            }
            lists.add(new WrapList(kind, open, match[open], firsts, lasts, dot));
        }

        private void annotations(List<? extends AnnotationTree> annotations, Annotated annotated) {
            for (var annotation : annotations) {
                var end = last(annotation);
                if (end >= 0) {
                    annotationEnds[end] = annotated;
                }
            }
        }

        @Override
        public Void visitImport(ImportTree tree, Void unused) {
            return null;
        }

        @Override
        public Void visitClass(ClassTree tree, Void unused) {
            var start = first(tree);
            if (start >= 0) {
                annotations(tree.getModifiers().getAnnotations(), Annotated.CLASS);
                var modifiersEnd = endOf(tree.getModifiers());
                var from = (modifiersEnd >= 0) ? atOrAfter(modifiersEnd) : start;
                var open = find(from, "{", tokens.size());
                if (open >= 0) {
                    if (braces[open] == Brace.BLOCK) {
                        // An anonymous class's body was marked as one by its new expression.
                        brace(open, Brace.CLASS);
                    }
                    if (tree.getKind() == Tree.Kind.RECORD) {
                        var header = find(from, "(", open);
                        if (header >= 0) {
                            paren(header, Paren.DECLARATION);
                            var components = new ArrayList<Tree>();
                            for (var member : tree.getMembers()) {
                                var memberStart = startOf(member);
                                if ((member instanceof VariableTree) && (memberStart >= 0) && (memberStart < tokens.get(open).start())) {
                                    components.add(member);
                                }
                            }
                            list(ListKind.PARAMETERS, header, components);
                        }
                    }
                    members(tree, open);
                }
            }
            return super.visitClass(tree, unused);
        }

        /**
         * Marks where each member of a class starts, its enum constants and the commas between them, and the annotations
         * of its fields and methods.
         */
        private void members(ClassTree tree, int open) {
            var bodyStart = tokens.get(open).start();
            var enumEnd = -1;
            if (tree.getKind() == Tree.Kind.ENUM) {
                var close = (match[open] >= 0) ? match[open] : tokens.size();
                var semicolon = find(open + 1, ";", close);
                enumEnd = (semicolon >= 0) ? tokens.get(semicolon).start() : tokens.get(Math.min(close, tokens.size() - 1)).start();
                var depth = 0;
                for (var i = open + 1; (i < close) && (i < tokens.size()) && (tokens.get(i).start() < enumEnd); i++) {
                    var text = tokens.get(i).text();
                    if (tokens.get(i).kind() == Kind.OPERATOR) {
                        switch (text) {
                            case "(", "[", "{" -> depth++;
                            case ")", "]", "}" -> depth--;
                            case "," -> memberCommas[i] = (depth == 0);
                            default -> {
                            }
                        }
                    }
                }
            }
            var constantsEnd = enumEnd;
            for (var member : tree.getMembers()) {
                var start = startOf(member);
                if (start < bodyStart) {
                    continue;
                }
                var kind = switch (member) {
                    case VariableTree constant when start < constantsEnd -> {
                        enumConstantArguments(constant);
                        yield Member.ENUM_CONSTANT;
                    }
                    case VariableTree variable -> {
                        annotations(variable.getModifiers().getAnnotations(), Annotated.FIELD);
                        yield Member.FIELD;
                    }
                    case MethodTree method -> {
                        annotations(method.getModifiers().getAnnotations(), Annotated.METHOD);
                        yield Member.METHOD;
                    }
                    case ClassTree _ -> Member.CLASS;
                    case BlockTree _ -> Member.INITIALIZER;
                    default -> Member.NONE;
                };
                if (kind != Member.NONE) {
                    markMember(start, kind);
                }
            }
        }

        /**
         * Marks an enum constant's arguments as a call's, as in {@code RED(255, 0, 0)}.
         */
        private void enumConstantArguments(VariableTree constant) {
            var name = first(constant);
            if ((name >= 0) && (constant.getInitializer() instanceof NewClassTree creation) && isOperator(name + 1, "(")) {
                paren(name + 1, Paren.CALL);
                list(ListKind.CALL_ARGUMENTS, name + 1, creation.getArguments());
            }
        }

        @Override
        public Void visitMethod(MethodTree tree, Void unused) {
            var start = first(tree);
            if (start >= 0) {
                var header = new ArrayList<Tree>(tree.getTypeParameters());
                header.add(tree.getModifiers());
                if (tree.getReturnType() != null) {
                    header.add(tree.getReturnType());
                }
                var from = start;
                for (var part : header) {
                    var end = endOf(part);
                    if (end >= 0) {
                        from = Math.max(from, atOrAfter(end));
                    }
                }
                var limit = (tree.getBody() != null) ? Math.max(first(tree.getBody()), 0) : tokens.size();
                var open = find(from, "(", (limit > 0) ? limit : tokens.size());
                if ((open > 0) && (tokens.get(open - 1).kind() == Kind.IDENTIFIER)) {
                    paren(open, Paren.DECLARATION);
                    list(ListKind.PARAMETERS, open, tree.getParameters());
                }
                if (tree.getBody() != null) {
                    brace(first(tree.getBody()), Brace.METHOD);
                }
            }
            return super.visitMethod(tree, unused);
        }

        @Override
        public Void visitBlock(BlockTree tree, Void unused) {
            var start = first(tree);
            if (start >= 0) {
                var open = isOperator(start, "{") ? start : find(start, "{", tokens.size());
                if ((open >= 0) && (braces[open] == Brace.BLOCK)) {
                    brace(open, Brace.BLOCK);
                }
            }
            return super.visitBlock(tree, unused);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree tree, Void unused) {
            var start = first(tree);
            var bodyStart = first(tree.getBody());
            if ((start >= 0) && (bodyStart > start)) {
                if (isOperator(start, "(")) {
                    paren(start, Paren.LAMBDA);
                }
                var arrow = find(start, "->", bodyStart);
                role(arrow, Role.LAMBDA_ARROW, "->");
                if (tree.getBody() instanceof BlockTree) {
                    brace(bodyStart, Brace.LAMBDA);
                }
            }
            return super.visitLambdaExpression(tree, unused);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
            var open = after(tree.getMethodSelect());
            if (isOperator(open, "(")) {
                paren(open, Paren.CALL);
                var chained = (tree.getMethodSelect() instanceof MemberSelectTree select) &&
                    (select.getExpression() instanceof MethodInvocationTree) &&
                    tree.getTypeArguments().isEmpty() &&
                    isOperator(open - 2, ".");
                list(ListKind.CALL_ARGUMENTS, open, tree.getArguments(), chained ? open - 2 : -1);
                if (!tree.getTypeArguments().isEmpty() && (open >= 2) && tokens.get(open - 2).text().endsWith(">")) {
                    // The closing bracket may be lexed with another, as in .<List<String>>of().
                    role(open - 2, Role.TYPE_ARGUMENTS_BEFORE_NAME, tokens.get(open - 2).text());
                }
            }
            return super.visitMethodInvocation(tree, unused);
        }

        @Override
        public Void visitNewClass(NewClassTree tree, Void unused) {
            var open = after(tree.getIdentifier());
            if (isOperator(open, "(") && (startOf(tree.getIdentifier()) >= 0)) {
                paren(open, Paren.CALL);
                list(ListKind.CALL_ARGUMENTS, open, tree.getArguments());
                if ((tree.getClassBody() != null) && (match[open] >= 0)) {
                    var body = match[open] + 1;
                    if (isOperator(body, "{")) {
                        brace(body, Brace.ANONYMOUS_CLASS);
                    }
                }
            }
            return super.visitNewClass(tree, unused);
        }

        @Override
        public Void visitAnnotation(AnnotationTree tree, Void unused) {
            var open = after(tree.getAnnotationType());
            if (isOperator(open, "(") && (last(tree) >= open)) {
                paren(open, Paren.ANNOTATION);
            }
            inAnnotation++;
            try {
                return super.visitAnnotation(tree, unused);
            } finally {
                inAnnotation--;
            }
        }

        @Override
        public Void visitNewArray(NewArrayTree tree, Void unused) {
            var start = first(tree);
            if ((tree.getInitializers() != null) && (start >= 0)) {
                var open = isOperator(start, "{") ? start : find(start, "{", tokens.size());
                if (open >= 0) {
                    brace(open, (inAnnotation > 0) ? Brace.ANNOTATION_INITIALIZER : Brace.ARRAY_INITIALIZER);
                }
            }
            return super.visitNewArray(tree, unused);
        }

        @Override
        public Void visitTypeCast(TypeCastTree tree, Void unused) {
            paren(first(tree), Paren.CAST);
            return super.visitTypeCast(tree, unused);
        }

        @Override
        public Void visitBinary(BinaryTree tree, Void unused) {
            var operator = after(tree.getLeftOperand());
            if ((operator >= 0) && (tokens.get(operator).kind() == Kind.OPERATOR)) {
                roles[operator] = Role.BINARY;
            }
            return super.visitBinary(tree, unused);
        }

        @Override
        public Void visitUnary(UnaryTree tree, Void unused) {
            var postfix = (tree.getKind() == Tree.Kind.POSTFIX_INCREMENT) || (tree.getKind() == Tree.Kind.POSTFIX_DECREMENT);
            var operator = postfix ? last(tree) : first(tree);
            if ((operator >= 0) && (tokens.get(operator).kind() == Kind.OPERATOR)) {
                roles[operator] = postfix ? Role.POSTFIX : Role.UNARY;
            }
            return super.visitUnary(tree, unused);
        }

        @Override
        public Void visitConditionalExpression(ConditionalExpressionTree tree, Void unused) {
            role(after(tree.getCondition()), Role.TERNARY_QUESTION, "?");
            role(after(tree.getTrueExpression()), Role.TERNARY_COLON, ":");
            return super.visitConditionalExpression(tree, unused);
        }

        @Override
        public Void visitIf(IfTree tree, Void unused) {
            keywordParen(tree, Paren.IF);
            body(tree.getThenStatement());
            if (!(tree.getElseStatement() instanceof IfTree)) {
                body(tree.getElseStatement());
            }
            return super.visitIf(tree, unused);
        }

        @Override
        public Void visitWhileLoop(WhileLoopTree tree, Void unused) {
            keywordParen(tree, Paren.WHILE);
            body(tree.getStatement());
            return super.visitWhileLoop(tree, unused);
        }

        @Override
        public Void visitDoWhileLoop(DoWhileLoopTree tree, Void unused) {
            var keyword = after(tree.getStatement());
            role(keyword, Role.DO_WHILE, "while");
            if (keyword >= 0) {
                paren(keyword + 1, Paren.WHILE);
            }
            body(tree.getStatement());
            return super.visitDoWhileLoop(tree, unused);
        }

        @Override
        public Void visitForLoop(ForLoopTree tree, Void unused) {
            keywordParen(tree, Paren.FOR);
            body(tree.getStatement());
            return super.visitForLoop(tree, unused);
        }

        @Override
        public Void visitEnhancedForLoop(EnhancedForLoopTree tree, Void unused) {
            keywordParen(tree, Paren.FOR);
            role(after(tree.getVariable()), Role.FOREACH_COLON, ":");
            body(tree.getStatement());
            return super.visitEnhancedForLoop(tree, unused);
        }

        @Override
        public Void visitSwitch(SwitchTree tree, Void unused) {
            switchBraces(tree, Brace.SWITCH);
            return super.visitSwitch(tree, unused);
        }

        @Override
        public Void visitSwitchExpression(SwitchExpressionTree tree, Void unused) {
            switchBraces(tree, Brace.SWITCH_EXPRESSION);
            return super.visitSwitchExpression(tree, unused);
        }

        private void switchBraces(Tree tree, Brace brace) {
            var keyword = first(tree);
            if ((keyword >= 0) && isOperator(keyword + 1, "(")) {
                paren(keyword + 1, Paren.SWITCH);
                var close = match[keyword + 1];
                if ((close >= 0) && isOperator(close + 1, "{")) {
                    brace(close + 1, brace);
                }
            }
        }

        @Override
        public Void visitCase(CaseTree tree, Void unused) {
            var start = first(tree);
            if (start >= 0) {
                role(start, Role.CASE_LABEL, tokens.get(start).text());
                var labelsEnd = start;
                for (var label : tree.getLabels()) {
                    labelsEnd = Math.max(labelsEnd, last(label));
                }
                if (tree.getGuard() != null) {
                    labelsEnd = Math.max(labelsEnd, last(tree.getGuard()));
                }
                if (tree.getCaseKind() == CaseTree.CaseKind.RULE) {
                    role(find(labelsEnd + 1, "->", tokens.size()), Role.CASE_ARROW, "->");
                } else {
                    role(find(labelsEnd + 1, ":", tokens.size()), Role.CASE_COLON, ":");
                }
            }
            return super.visitCase(tree, unused);
        }

        @Override
        public Void visitLabeledStatement(LabeledStatementTree tree, Void unused) {
            var start = first(tree);
            if (start >= 0) {
                role(start + 1, Role.LABEL_COLON, ":");
            }
            return super.visitLabeledStatement(tree, unused);
        }

        @Override
        public Void visitAssert(AssertTree tree, Void unused) {
            if (tree.getDetail() != null) {
                role(after(tree.getCondition()), Role.ASSERT_COLON, ":");
            }
            return super.visitAssert(tree, unused);
        }

        @Override
        public Void visitTry(TryTree tree, Void unused) {
            if (!tree.getResources().isEmpty()) {
                keywordParen(tree, Paren.TRY);
            }
            return super.visitTry(tree, unused);
        }

        @Override
        public Void visitCatch(CatchTree tree, Void unused) {
            keywordParen(tree, Paren.CATCH);
            return super.visitCatch(tree, unused);
        }

        @Override
        public Void visitSynchronized(SynchronizedTree tree, Void unused) {
            keywordParen(tree, Paren.SYNCHRONIZED);
            return super.visitSynchronized(tree, unused);
        }
    }
}
