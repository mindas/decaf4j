package decaf4j.analysis;

import com.sun.source.tree.ArrayAccessTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.YieldTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;

/**
 * Inline (Ctrl+Alt+N), as IntelliJ IDEA's: puts what a variable, a constant or a method stands for where it is used, and
 * takes the declaration away.
 *
 * <ul>
 *   <li>A local variable must be declared with a value, on its own, and never assigned again: each use becomes the
 *   value, in parentheses where an operator around it needs them.</li>
 *   <li>A field must be final, or never assigned, with a value where it is declared; its uses in the files of the
 *   project that name it are replaced.</li>
 *   <li>A method must be in the project's sources, neither override nor be overridden, not call itself, not be
 *   referred to by a method reference, and not take varargs; its body must be a single {@code return}, or have no
 *   {@code return} at all (then each call must be a statement of its own, which the body's statements replace). Each
 *   parameter becomes the call's argument, and the members the body uses without a qualifier are qualified by the
 *   call's receiver, if it has one. Inlining every call takes the method away; inlining the one call at the caret
 *   keeps it.</li>
 * </ul>
 */
public final class Inline {

    /**
     * What Inline would inline at the caret, for its dialog: what kind of declaration it is ("method"), its name, how
     * many uses it has, and whether the caret is on a call of it rather than its declaration.
     */
    public value record Target(String kind, String name, int uses, boolean atUse) {
    }

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final List<Path> javaFiles;
    private final BooleanSupplier cancelled;

    Inline(JavaAnalyzer analyzer, Path file, String text, Map<Path, String> unsaved, List<Path> javaFiles, BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.javaFiles = javaFiles;
        this.cancelled = cancelled;
    }

    /**
     * A use of what is inlined: its file's tree and where it is.
     */
    private value record Use(CompilationUnitTree unit, TreePath path, int start, int end) {
    }

    /**
     * What is inlined, the analysis it was found in, its declaration and its uses.
     */
    private value record Found(JavaAnalyzer.Batch batch, Element element, TreePath declaration, List<Use> uses, Use atCaret) {
    }

    Target target(Pos pos) throws IOException {
        var found = find(pos);
        var kind = switch (found.element().getKind()) {
            case METHOD -> "method";
            case FIELD -> "field";
            default -> "variable";
        };
        return new Target(kind, found.element().getSimpleName().toString(), found.uses().size(), found.atCaret() != null);
    }

    Refactoring inline(Pos pos, boolean thisUseOnly) throws IOException {
        var found = find(pos);
        var uses = found.uses();
        if (thisUseOnly) {
            if (found.atCaret() == null) {
                throw new IllegalArgumentException("put the caret on a use to inline only it");
            }
            uses = List.of(found.atCaret());
        }
        var edits = new LinkedHashMap<CompilationUnitTree, TextEdits>();
        var element = found.element();
        if (element instanceof ExecutableElement) {
            inlineMethod(found, uses, edits);
        } else {
            inlineVariable(found, uses, edits);
        }
        if (!thisUseOnly) {
            var declarationUnit = found.declaration().getCompilationUnit();
            var source = found.batch().text(declarationUnit);
            var editsThere = edits.computeIfAbsent(declarationUnit, _ -> new TextEdits(source));
            remove(found.batch(), declarationUnit, found.declaration(), editsThere);
        }
        var changes = new ArrayList<Refactoring.FileChange>();
        for (var entry : edits.entrySet()) {
            changes.add(entry.getValue().change(found.batch().path(entry.getKey()), null));
        }
        var title = "Inline " + Rename.kind(element) + " " + element.getSimpleName();
        var refactoring = new Refactoring(title, changes, List.of());
        return refactoring.withConflicts(Refactorings.newErrors(analyzer, found.batch(), unsaved, changes, message -> message, cancelled));
    }

    private Found find(Pos pos) throws IOException {
        var alone = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var element = elementAt(alone, pos);
        var batch = alone;
        var local = Extract.isLocal(element) || element.getModifiers().contains(Modifier.PRIVATE);
        if (!local) {
            var name = element.getSimpleName().toString();
            var naming = JavaAnalyzer.filesNaming(file, text, name, unsaved, javaFiles, cancelled);
            batch = analyzer.analyseTogether(naming, unsaved, Set.of(), cancelled);
            element = elementAt(batch, pos);
        }
        var declaration = batch.context.trees.getPath(element);
        if (declaration == null) {
            throw new IllegalArgumentException(JavaAnalyzer.describe(element) + " is not declared in the project's sources");
        }
        var uses = new ArrayList<Use>();
        Use atCaret = null;
        var caretUnit = batch.unit(file);
        var caret = batch.context.lines(caretUnit).offset(pos);
        for (var unit : batch.units) {
            var paths = pathsOfNames(batch, unit);
            for (var use : batch.context.names(unit)) {
                if (use.declaring() || !element.equals(use.element())) {
                    continue;
                }
                var path = paths.get(use.start());
                if (path == null) {
                    continue;
                }
                var found = new Use(unit, path, use.start(), use.end());
                uses.add(found);
                if ((unit == caretUnit) && (use.start() <= caret) && (caret <= use.end())) {
                    atCaret = found;
                }
            }
        }
        var result = new Found(batch, element, declaration, uses, atCaret);
        check(result);
        return result;
    }

    /**
     * What the name at {@code pos} refers to, when it is a variable, field or method; throws
     * {@link IllegalArgumentException} otherwise.
     */
    private Element elementAt(JavaAnalyzer.Batch batch, Pos pos) {
        var unit = batch.unit(file);
        var element = batch.context.elementAt(unit, batch.context.lines(unit).offset(pos));
        if (element == null) {
            throw new IllegalArgumentException("put the caret on a variable, field or method");
        }
        return switch (element.getKind()) {
            case LOCAL_VARIABLE, FIELD, METHOD -> element;
            case PARAMETER -> throw new IllegalArgumentException("a parameter cannot be inlined");
            default -> throw new IllegalArgumentException(JavaAnalyzer.describe(element) + " cannot be inlined");
        };
    }

    /**
     * The tree of each name in a file, by where it starts: an identifier, or a member select or reference whose name it
     * is.
     */
    static Map<Integer, TreePath> pathsOfNames(JavaAnalyzer.Batch batch, CompilationUnitTree unit) {
        var source = batch.text(unit);
        var positions = batch.context.positions;
        var found = new HashMap<Integer, TreePath>();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree identifier, Void unused) {
                found.put((int) positions.getStartPosition(identifier), getCurrentPath());
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree select, Void unused) {
                var name = select.getIdentifier().toString();
                var end = (int) positions.getEndPosition(select);
                var start = end - name.length();
                if ((start >= 0) && source.startsWith(name, start)) {
                    found.put(start, getCurrentPath());
                }
                return super.visitMemberSelect(select, unused);
            }

            @Override
            public Void visitMemberReference(MemberReferenceTree reference, Void unused) {
                var name = reference.getName().toString();
                var end = (int) positions.getEndPosition(reference);
                var start = end - name.length();
                if ((start >= 0) && source.startsWith(name, start)) {
                    found.put(start, getCurrentPath());
                }
                return super.visitMemberReference(reference, unused);
            }
        }.scan(unit, null);
        return found;
    }

    /**
     * Refuses what cannot be inlined.
     */
    private static void check(Found found) {
        var element = found.element();
        var batch = found.batch();
        if (element instanceof ExecutableElement method) {
            var tree = (MethodTree) found.declaration().getLeaf();
            if (tree.getBody() == null) {
                throw new IllegalArgumentException(JavaAnalyzer.describe(method) + " has no body");
            }
            if (method.isVarArgs()) {
                throw new IllegalArgumentException("a method taking varargs cannot be inlined");
            }
            if (Rename.family(batch, method).size() > 1) {
                throw new IllegalArgumentException(JavaAnalyzer.describe(method) + " overrides or is overridden");
            }
            for (var use : found.uses()) {
                if (use.path().getLeaf() instanceof MemberReferenceTree) {
                    throw new IllegalArgumentException(JavaAnalyzer.describe(method) + " is used as a method reference");
                }
                if (within(use.path(), tree)) {
                    throw new IllegalArgumentException(JavaAnalyzer.describe(method) + " calls itself");
                }
                if (!(use.path().getParentPath().getLeaf() instanceof MethodInvocationTree)) {
                    throw new IllegalArgumentException(JavaAnalyzer.describe(method) + " is used other than by a call");
                }
            }
            body(found);
            return;
        }
        var variable = (VariableTree) found.declaration().getLeaf();
        if (variable.getInitializer() == null) {
            throw new IllegalArgumentException(element.getSimpleName() + " has no value where it is declared");
        }
        if (variable.getInitializer() instanceof NewArrayTree array && (array.getType() == null)) {
            throw new IllegalArgumentException(element.getSimpleName() + " has an array initializer, which needs its declaration");
        }
        var parent = found.declaration().getParentPath().getLeaf();
        if ((element.getKind() == ElementKind.LOCAL_VARIABLE) && !(parent instanceof BlockTree) && !(parent instanceof CaseTree)) {
            throw new IllegalArgumentException(element.getSimpleName() + " is not declared in a block");
        }
        if (declaredWithOthers(batch, found.declaration())) {
            throw new IllegalArgumentException(element.getSimpleName() + " is declared with others: give it a declaration of its own");
        }
        for (var use : found.uses()) {
            if (isAssigned(use.path())) {
                var named = element.getSimpleName();
                throw new IllegalArgumentException(named + " is assigned where it is used, so its value is not always the same");
            }
        }
    }

    /**
     * Whether a variable shares its declaration with others ({@code int a = 1, b = 2;}): javac gives them the same start.
     */
    private static boolean declaredWithOthers(JavaAnalyzer.Batch batch, TreePath declaration) {
        var parent = declaration.getParentPath().getLeaf();
        var start = batch.context.positions.getStartPosition(declaration.getLeaf());
        List<? extends Tree> siblings = switch (parent) {
            case BlockTree block -> block.getStatements();
            case ClassTree type -> type.getMembers();
            default -> List.of();
        };
        for (var sibling : siblings) {
            if ((sibling != declaration.getLeaf()) &&
                (sibling instanceof VariableTree) &&
                (batch.context.positions.getStartPosition(sibling) == start)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAssigned(TreePath use) {
        var leaf = use.getLeaf();
        var parent = use.getParentPath().getLeaf();
        return ((parent instanceof AssignmentTree assignment) && (assignment.getVariable() == leaf)) ||
            ((parent instanceof CompoundAssignmentTree compound) && (compound.getVariable() == leaf)) ||
            ((parent instanceof UnaryTree unary) && switch (unary.getKind()) {
                case PREFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_INCREMENT, POSTFIX_DECREMENT -> true;
                default -> false;
            });
    }

    private static boolean within(TreePath path, Tree ancestor) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() == ancestor) {
                return true;
            }
        }
        return false;
    }

    private void inlineVariable(Found found, List<Use> uses, Map<CompilationUnitTree, TextEdits> edits) {
        var batch = found.batch();
        var variable = (VariableTree) found.declaration().getLeaf();
        var initializer = variable.getInitializer();
        var declarationSource = batch.text(found.declaration().getCompilationUnit());
        var value = declarationSource.substring(
            (int) batch.context.positions.getStartPosition(initializer),
            (int) batch.context.positions.getEndPosition(initializer)
        );
        for (var use : uses) {
            var source = batch.text(use.unit());
            var replaced = use.path();
            var start = (int) batch.context.positions.getStartPosition(replaced.getLeaf());
            var end = (int) batch.context.positions.getEndPosition(replaced.getLeaf());
            var wrapped = needsParentheses(initializer, replaced) ? "(" + value + ")" : value;
            edits.computeIfAbsent(use.unit(), _ -> new TextEdits(source)).replace(start, end, wrapped);
        }
    }

    /**
     * Whether code put in place of {@code replaced} needs parentheses: when it is not a primary (a name, literal, call,
     * field, {@code new}, array element or parenthesized code) and the code around it is an operator.
     */
    static boolean needsParentheses(Tree inserted, TreePath replaced) {
        var primary = switch (inserted) {
            case IdentifierTree _, LiteralTree _, MethodInvocationTree _, MemberSelectTree _ -> true;
            case NewClassTree _, ArrayAccessTree _, ParenthesizedTree _, NewArrayTree _ -> true;
            default -> false;
        };
        if (primary) {
            return false;
        }
        var leaf = replaced.getLeaf();
        var parent = replaced.getParentPath().getLeaf();
        return switch (parent) {
            case MethodInvocationTree call -> !call.getArguments().contains(leaf);
            case NewClassTree created -> !created.getArguments().contains(leaf);
            case VariableTree _, ReturnTree _, ExpressionStatementTree _, ParenthesizedTree _, YieldTree _ -> false;
            case AssignmentTree assignment -> assignment.getExpression() != leaf;
            case ArrayAccessTree access -> access.getIndex() != leaf;
            case BinaryTree binary -> {
                var inner = precedence(inserted);
                var outer = precedence(binary);
                yield (inner < outer) || ((inner == outer) && (binary.getRightOperand() == leaf));
            }
            case ConditionalExpressionTree conditional ->
                (precedence(inserted) <= precedence(conditional)) && (conditional.getCondition() == leaf);
            default -> true;
        };
    }

    /**
     * How tightly an operator binds, higher binding tighter, as the Java Language Specification orders them.
     */
    private static int precedence(Tree tree) {
        return switch (tree.getKind()) {
            case MULTIPLY, DIVIDE, REMAINDER -> 12;
            case PLUS, MINUS -> 11;
            case LEFT_SHIFT, RIGHT_SHIFT, UNSIGNED_RIGHT_SHIFT -> 10;
            case LESS_THAN, GREATER_THAN, LESS_THAN_EQUAL, GREATER_THAN_EQUAL, INSTANCE_OF -> 9;
            case EQUAL_TO, NOT_EQUAL_TO -> 8;
            case AND -> 7;
            case XOR -> 6;
            case OR -> 5;
            case CONDITIONAL_AND -> 4;
            case CONDITIONAL_OR -> 3;
            case CONDITIONAL_EXPRESSION -> 2;
            case LAMBDA_EXPRESSION, ASSIGNMENT -> 1;
            default -> (tree instanceof UnaryTree) || (tree instanceof TypeCastTree) ? 13 : 1;
        };
    }

    /**
     * How a method's body is inlined: as the expression it returns, as its one statement's expression, or as its
     * statements.
     */
    private enum Shape {
        RETURNED,
        EXPRESSION,
        STATEMENTS
    }

    private static Shape body(Found found) {
        var tree = (MethodTree) found.declaration().getLeaf();
        var statements = tree.getBody().getStatements();
        if ((statements.size() == 1) && (statements.getFirst() instanceof ReturnTree returned) && (returned.getExpression() != null)) {
            return Shape.RETURNED;
        }
        var returns = new ArrayList<ReturnTree>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitReturn(ReturnTree returned, Void unused) {
                returns.add(returned);
                return null;
            }

            @Override
            public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                return null;
            }

            @Override
            public Void visitClass(ClassTree type, Void unused) {
                return null;
            }
        }.scan(tree.getBody(), null);
        if (!returns.isEmpty()) {
            throw new IllegalArgumentException("a method can be inlined when its body is one return, or has no return at all");
        }
        for (var use : found.uses()) {
            var call = use.path().getParentPath();
            if (!(call.getParentPath().getLeaf() instanceof ExpressionStatementTree)) {
                throw new IllegalArgumentException("a call of a method with statements must be a statement of its own");
            }
        }
        var oneExpression = (statements.size() == 1) && (statements.getFirst() instanceof ExpressionStatementTree);
        return oneExpression ? Shape.EXPRESSION : Shape.STATEMENTS;
    }

    private void inlineMethod(Found found, List<Use> uses, Map<CompilationUnitTree, TextEdits> edits) {
        var batch = found.batch();
        var method = (ExecutableElement) found.element();
        var tree = (MethodTree) found.declaration().getLeaf();
        var declarationUnit = found.declaration().getCompilationUnit();
        var declarationSource = batch.text(declarationUnit);
        var shape = body(found);
        Tree inserted = switch (shape) {
            case RETURNED -> ((ReturnTree) tree.getBody().getStatements().getFirst()).getExpression();
            case EXPRESSION -> ((ExpressionStatementTree) tree.getBody().getStatements().getFirst()).getExpression();
            case STATEMENTS -> tree.getBody();
        };
        var insertedPath = batch.context.trees.getPath(declarationUnit, inserted);
        int codeStart;
        int codeEnd;
        if (shape == Shape.STATEMENTS) {
            var statements = tree.getBody().getStatements();
            codeStart = Snippets.lineStart(declarationSource, (int) batch.context.positions.getStartPosition(statements.getFirst()));
            codeEnd = (int) batch.context.positions.getEndPosition(statements.getLast());
        } else {
            codeStart = (int) batch.context.positions.getStartPosition(inserted);
            codeEnd = (int) batch.context.positions.getEndPosition(inserted);
        }
        for (var use : uses) {
            var callPath = use.path().getParentPath();
            var call = (MethodInvocationTree) callPath.getLeaf();
            var source = batch.text(use.unit());
            var receiver = (call.getMethodSelect() instanceof MemberSelectTree select)
                ? textOf(batch, source, select.getExpression())
                : null;
            var arguments = new ArrayList<String>();
            for (var argument : call.getArguments()) {
                arguments.add(textOf(batch, source, argument));
            }
            var code = substituted(
                batch,
                declarationUnit,
                method,
                insertedPath,
                codeStart,
                codeEnd,
                call.getArguments(),
                arguments,
                receiver
            );
            var siteEdits = edits.computeIfAbsent(use.unit(), _ -> new TextEdits(source));
            if (shape == Shape.STATEMENTS) {
                var statement = callPath.getParentPath().getLeaf();
                var start = (int) batch.context.positions.getStartPosition(statement);
                var end = (int) batch.context.positions.getEndPosition(statement);
                var indent = Snippets.indentAt(source, start);
                var bodyIndent = Snippets.indentAt(declarationSource, codeStart);
                var reindented = Snippets.reindent(code, bodyIndent, indent);
                siteEdits.replace(Snippets.lineStart(source, start), end, reindented);
                continue;
            }
            var start = (int) batch.context.positions.getStartPosition(call);
            var end = (int) batch.context.positions.getEndPosition(call);
            var wrapped = needsParentheses(inserted, callPath) ? "(" + code + ")" : code;
            siteEdits.replace(start, end, wrapped);
        }
    }

    private static String textOf(JavaAnalyzer.Batch batch, String source, Tree tree) {
        return source.substring((int) batch.context.positions.getStartPosition(tree), (int) batch.context.positions.getEndPosition(tree));
    }

    /**
     * The method's code between {@code start} and {@code end} with each parameter replaced by its argument (in
     * parentheses where needed), and, for a call with a receiver, the members it uses without a qualifier qualified by
     * the receiver ({@code this} replaced by it).
     */
    private static String substituted(JavaAnalyzer.Batch batch,
                                      CompilationUnitTree unit,
                                      ExecutableElement method,
                                      TreePath code,
                                      int start,
                                      int end,
                                      List<? extends ExpressionTree> argumentTrees,
                                      List<String> arguments,
                                      String receiver) {
        var source = batch.text(unit);
        var edits = new TextEdits(source.substring(start, end));
        var parameters = method.getParameters();
        var owner = (TypeElement) method.getEnclosingElement();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree identifier, Void unused) {
                var element = batch.context.trees.getElement(getCurrentPath());
                var from = (int) batch.context.positions.getStartPosition(identifier) - start;
                var to = (int) batch.context.positions.getEndPosition(identifier) - start;
                if ((from < 0) || (to > end - start)) {
                    return null;
                }
                var index = parameters.indexOf(element);
                if (index >= 0) {
                    var argument = arguments.get(index);
                    var wrapped = needsParentheses(argumentTrees.get(index), getCurrentPath()) ? "(" + argument + ")" : argument;
                    edits.replace(from, to, wrapped);
                    return null;
                }
                if (receiver == null) {
                    return null;
                }
                var name = identifier.getName().toString();
                if (name.equals("this")) {
                    edits.replace(from, to, receiver);
                } else if (isMemberOf(element, owner)) {
                    edits.insert(from, receiver + ".");
                }
                return null;
            }
        }.scan(code, null);
        return edits.change(Path.of("inlined"), null).after();
    }

    private static boolean isMemberOf(Element element, TypeElement owner) {
        if (element == null) {
            return false;
        }
        var kind = element.getKind();
        var member = (kind == ElementKind.FIELD) || (kind == ElementKind.METHOD);
        return member && !element.getModifiers().contains(Modifier.STATIC) && owner.equals(element.getEnclosingElement());
    }

    /**
     * Takes a declaration away, with its doc comment, and the blank line after it when one is before it too.
     */
    private static void remove(JavaAnalyzer.Batch batch, CompilationUnitTree unit, TreePath declaration, TextEdits edits) {
        var source = batch.text(unit);
        var leaf = declaration.getLeaf();
        var start = (int) batch.context.positions.getStartPosition(leaf);
        var end = (int) batch.context.positions.getEndPosition(leaf);
        var member = declaration.getParentPath().getLeaf() instanceof ClassTree;
        var from = member ? Extract.firstLineOf(batch.context, unit, leaf, source) : start;
        var lineStart = Snippets.lineStart(source, from);
        var lineEnd = Snippets.lineEnd(source, end);
        var alone = source.substring(lineStart, from).isBlank() && source.substring(end, lineEnd).isBlank();
        if (!alone) {
            edits.replace(start, end, "");
            return;
        }
        var to = Math.min(source.length(), lineEnd + 1);
        if (member && (blankLineBefore(source, lineStart) || opensBlockBefore(source, lineStart)) && (to < source.length())) {
            var nextEnd = Snippets.lineEnd(source, to);
            if (source.substring(to, nextEnd).isBlank()) {
                to = Math.min(source.length(), nextEnd + 1);
            }
        }
        edits.replace(lineStart, to, "");
    }

    private static boolean opensBlockBefore(String source, int lineStart) {
        if (lineStart == 0) {
            return false;
        }
        var previousStart = Snippets.lineStart(source, lineStart - 1);
        return source.substring(previousStart, lineStart - 1).strip().endsWith("{");
    }

    private static boolean blankLineBefore(String source, int lineStart) {
        if (lineStart == 0) {
            return false;
        }
        var previousStart = Snippets.lineStart(source, lineStart - 1);
        return source.substring(previousStart, lineStart - 1).isBlank();
    }
}
