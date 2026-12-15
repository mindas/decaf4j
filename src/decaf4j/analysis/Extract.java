package decaf4j.analysis;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Extract Variable (Ctrl+Alt+V), Extract Constant (Ctrl+Alt+C) and Extract Field (Ctrl+Alt+F), as IntelliJ IDEA's: the
 * expression selected, or with no selection the innermost one at the caret, is given a name, and replaced by it there
 * and, when the user chooses, wherever the same code gives the same type (in its method for a variable, in its class
 * for a constant or field).
 *
 * <ul>
 *   <li>A variable is declared just before the statement the expression is in (with {@code var}, or its type where
 *   {@code var} cannot be used or the language level is older than 10). A statement that is only the expression becomes
 *   the declaration. An expression that runs only sometimes, or more than once, where it is (on one side of
 *   {@code ?:}, after {@code &&} or {@code ||}, in a loop's condition, in a lambda's or a {@code case}'s expression,
 *   in an {@code if} or loop body without braces) is refused, as moving it would change when it runs.</li>
 *   <li>A constant is a {@code private static final} field at the top of the expression's class, with the expression
 *   as its value; it may not use a local, a parameter, {@code this} or an instance member.</li>
 *   <li>A field is a {@code private} field after the class's other fields: one in a method is set just before the
 *   expression's statement, as IntelliJ IDEA does by default, and one in a field's initializer is set where it is
 *   declared.</li>
 * </ul>
 */
public final class Extract {

    /**
     * What is extracted to.
     */
    public enum Kind {
        VARIABLE("variable"),
        CONSTANT("constant"),
        FIELD("field");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * What extracting the selection would take out: the expression's text, the name suggested for it, and how many times
     * the same code occurs where it could be replaced too, itself included.
     */
    public value record Proposal(String expression, String suggestedName, int occurrences) {
    }

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final BooleanSupplier cancelled;

    Extract(JavaAnalyzer analyzer, Path file, String text, Map<Path, String> unsaved, BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.cancelled = cancelled;
    }

    /**
     * The analysis, the file's tree and the expression extracted.
     */
    private value record Selected(JavaAnalyzer.Batch batch, CompilationUnitTree unit, TreePath expression, TypeMirror type) {

        String source() {
            return batch.text(unit);
        }

        int start() {
            return (int) batch.context.positions.getStartPosition(expression.getLeaf());
        }

        int end() {
            return (int) batch.context.positions.getEndPosition(expression.getLeaf());
        }

        String code() {
            return source().substring(start(), end());
        }
    }

    Proposal propose(Kind kind, Pos start, Pos end) throws IOException {
        var selected = select(kind, start, end);
        var occurrences = occurrences(kind, selected);
        return new Proposal(selected.code(), suggest(kind, selected), occurrences.size());
    }

    Refactoring extract(Kind kind, Pos start, Pos end, String name, boolean replaceAll) throws IOException {
        if (!SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)) {
            throw new IllegalArgumentException("“" + name + "” is not a Java name");
        }
        var selected = select(kind, start, end);
        var occurrences = replaceAll ? occurrences(kind, selected) : List.of(selected.expression());
        var edits = new TextEdits(selected.source());
        var names = new Snippets.TypeNames(selected.unit());
        switch (kind) {
            case VARIABLE -> variable(selected, occurrences, name, names, edits);
            case CONSTANT -> constant(selected, occurrences, name, names, edits);
            case FIELD -> field(selected, occurrences, name, names, edits);
        }
        names.addImports(edits);
        var change = edits.change(file, null);
        var title = "Extract " + kind.label() + " " + name;
        var refactoring = new Refactoring(title, List.of(change), List.of());
        var conflicts = Refactorings.newErrors(analyzer, selected.batch(), unsaved, List.of(change), message -> message, cancelled);
        return refactoring.withConflicts(conflicts);
    }

    private Selected select(Kind kind, Pos start, Pos end) throws IOException {
        var batch = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var unit = batch.unit(file);
        var lines = batch.context.lines(unit);
        var path = expressionAt(batch, unit, lines.offset(start), lines.offset(end));
        var type = batch.context.trees.getTypeMirror(path);
        if (Snippets.isVoidOrError(type) || (type.getKind() == TypeKind.NULL)) {
            throw new IllegalArgumentException("the expression has no type a " + kind.label() + " can have");
        }
        var selected = new Selected(batch, unit, path, type);
        checkPlace(kind, selected);
        return selected;
    }

    /**
     * The expression selected, its outer parentheses and spaces aside, or with no selection the innermost one at
     * {@code start}; throws {@link IllegalArgumentException} when there is none.
     */
    static TreePath expressionAt(JavaAnalyzer.Batch batch, CompilationUnitTree unit, int start, int end) {
        var source = batch.text(unit);
        var from = start;
        var to = end;
        while ((from < to) && Character.isWhitespace(source.charAt(from))) {
            from++;
        }
        while ((to > from) && (Character.isWhitespace(source.charAt(to - 1)) || (source.charAt(to - 1) == ';'))) {
            to--;
        }
        var positions = batch.context.positions;
        var exact = new ArrayList<TreePath>();
        var containing = new ArrayList<TreePath>();
        var selectFrom = from;
        var selectTo = to;
        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void unused) {
                if (tree instanceof ExpressionTree) {
                    var path = new TreePath(getCurrentPath(), tree);
                    var treeStart = positions.getStartPosition(tree);
                    var treeEnd = positions.getEndPosition(tree);
                    if ((treeStart == selectFrom) && (treeEnd == selectTo)) {
                        exact.add(path);
                    }
                    if ((treeStart <= selectFrom) && (selectTo <= treeEnd)) {
                        containing.add(path);
                    }
                }
                return super.scan(tree, unused);
            }
        }.scan(unit, null);
        TreePath found;
        if (from < to) {
            if (exact.isEmpty()) {
                throw new IllegalArgumentException("select a whole expression");
            }
            found = exact.getFirst();
        } else {
            if (containing.isEmpty()) {
                throw new IllegalArgumentException("put the caret in an expression, or select one");
            }
            found = containing.getLast();
        }
        while (found.getLeaf() instanceof ParenthesizedTree) {
            found = new TreePath(found, ((ParenthesizedTree) found.getLeaf()).getExpression());
        }
        return valueExpression(batch, found);
    }

    /**
     * The expression itself when it gives a value, else the one around it that does: a method's name gives its call, a
     * class's name the expression it is part of.
     */
    private static TreePath valueExpression(JavaAnalyzer.Batch batch, TreePath path) {
        var at = path;
        while (at != null) {
            var leaf = at.getLeaf();
            var parent = at.getParentPath();
            var element = batch.context.trees.getElement(at);
            var isName = (leaf instanceof IdentifierTree) || (leaf instanceof MemberSelectTree);
            var namesType = isName && ((element instanceof TypeElement) || (element instanceof PackageElement));
            var namesMethod = isName &&
                (parent != null) &&
                (parent.getLeaf() instanceof MethodInvocationTree call) &&
                (call.getMethodSelect() == leaf);
            var namesClassMade = (parent != null) &&
                (parent.getLeaf() instanceof NewClassTree created) &&
                (created.getIdentifier() == leaf);
            if (!(leaf instanceof ExpressionTree) || !(namesType || namesMethod || namesClassMade)) {
                break;
            }
            at = parent;
        }
        if ((at == null) || !(at.getLeaf() instanceof ExpressionTree)) {
            throw new IllegalArgumentException("put the caret in an expression, or select one");
        }
        var parent = at.getParentPath().getLeaf();
        var assigned = ((parent instanceof AssignmentTree assignment) && (assignment.getVariable() == at.getLeaf())) ||
            ((parent instanceof CompoundAssignmentTree compound) && (compound.getVariable() == at.getLeaf())) ||
            ((parent instanceof UnaryTree unary) && isIncrement(unary));
        if (assigned) {
            throw new IllegalArgumentException("a variable that is assigned cannot be extracted");
        }
        return at;
    }

    private static boolean isIncrement(UnaryTree unary) {
        return switch (unary.getKind()) {
            case PREFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_INCREMENT, POSTFIX_DECREMENT -> true;
            default -> false;
        };
    }

    /**
     * Refuses an expression the kind cannot be extracted from where it is.
     */
    private static void checkPlace(Kind kind, Selected selected) {
        for (var at = selected.expression(); at != null; at = at.getParentPath()) {
            if (at.getLeaf() instanceof AnnotationTree) {
                if (kind != Kind.CONSTANT) {
                    throw new IllegalArgumentException("an annotation's value can only be extracted to a constant");
                }
            }
        }
        switch (kind) {
            case VARIABLE -> anchor(selected.expression());
            case CONSTANT -> usesOnlyStatics(selected);
            case FIELD -> {
                if (enclosingClass(selected.expression()) == null) {
                    throw new IllegalArgumentException("the expression is not in a class");
                }
            }
        }
    }

    /**
     * The statement in a block that the expression is in, before which what it needs is declared; throws
     * {@link IllegalArgumentException} when moving the expression there would change when or how often it runs, or it
     * is not in a statement.
     */
    static TreePath anchor(TreePath expression) {
        var path = expression;
        while (path.getParentPath() != null) {
            var leaf = path.getLeaf();
            var parent = path.getParentPath().getLeaf();
            switch (parent) {
                case BlockTree _ -> {
                    return path;
                }
                case CaseTree caseTree -> {
                    if (leaf instanceof StatementTree) {
                        if (caseTree.getBody() == leaf) {
                            throw new IllegalArgumentException("the expression is a case's only statement: add braces first");
                        }
                        return path;
                    }
                    if (caseTree.getBody() == leaf) {
                        throw new IllegalArgumentException("the expression is in a case's expression");
                    }
                }
                case LambdaExpressionTree lambda when lambda.getBody() == leaf ->
                    throw new IllegalArgumentException("the expression is in a lambda's expression body: make it a block first");
                case ConditionalExpressionTree conditional when conditional.getCondition() != leaf ->
                    throw new IllegalArgumentException("the expression runs on one side of ?: only");
                case BinaryTree binary when isShortCircuit(binary) && (binary.getRightOperand() == leaf) ->
                    throw new IllegalArgumentException("the expression runs only when the left side of " + operator(binary) + " lets it");
                case WhileLoopTree loop when loop.getCondition() == leaf ->
                    throw new IllegalArgumentException("the expression is a loop's condition, run each time round");
                case DoWhileLoopTree loop when loop.getCondition() == leaf ->
                    throw new IllegalArgumentException("the expression is a loop's condition, run each time round");
                case ForLoopTree loop when (loop.getCondition() == leaf) || loop.getUpdate().contains(leaf) ->
                    throw new IllegalArgumentException("the expression runs each time round the loop");
                case ClassTree _ -> throw new IllegalArgumentException("the expression is not in a method's body");
                case MethodTree _ -> throw new IllegalArgumentException("the expression is not in a method's body");
                default -> {
                    if ((leaf instanceof StatementTree) && (parent instanceof StatementTree) && !(parent instanceof LabeledStatementTree)) {
                        throw new IllegalArgumentException("the statement is a body without braces: add braces first");
                    }
                }
            }
            path = path.getParentPath();
        }
        throw new IllegalArgumentException("the expression is not in a method's body");
    }

    private static boolean isShortCircuit(BinaryTree binary) {
        return (binary.getKind() == Tree.Kind.CONDITIONAL_AND) || (binary.getKind() == Tree.Kind.CONDITIONAL_OR);
    }

    private static String operator(BinaryTree binary) {
        return (binary.getKind() == Tree.Kind.CONDITIONAL_AND) ? "&&" : "||";
    }

    /**
     * Refuses an expression a constant cannot hold: one using a local, a parameter, {@code this}, {@code super} or an
     * instance member.
     */
    private static void usesOnlyStatics(Selected selected) {
        var context = selected.batch().context;
        var start = selected.start();
        var end = selected.end();
        for (var use : context.names(selected.unit())) {
            if ((use.start() < start) || (use.end() > end)) {
                continue;
            }
            var element = use.element();
            var name = selected.source().substring(use.start(), use.end());
            if (name.equals("this") || name.equals("super")) {
                throw new IllegalArgumentException("a constant cannot use " + name);
            }
            if (isLocal(element) || isInstanceMember(element)) {
                throw new IllegalArgumentException("a constant cannot use " + JavaAnalyzer.describe(element));
            }
        }
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree identifier, Void unused) {
                var name = identifier.getName().toString();
                if (name.equals("this") || name.equals("super")) {
                    throw new IllegalArgumentException("a constant cannot use " + name);
                }
                return null;
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                var method = context.trees.getElement(new TreePath(getCurrentPath(), call.getMethodSelect()));
                if ((call.getMethodSelect() instanceof IdentifierTree) && isInstanceMember(method)) {
                    throw new IllegalArgumentException("a constant cannot use " + JavaAnalyzer.describe(method));
                }
                return super.visitMethodInvocation(call, unused);
            }
        }.scan(selected.expression(), null);
    }

    static boolean isLocal(Element element) {
        return switch (element.getKind()) {
            case LOCAL_VARIABLE, PARAMETER, EXCEPTION_PARAMETER, RESOURCE_VARIABLE, BINDING_VARIABLE -> true;
            default -> false;
        };
    }

    static boolean isInstanceMember(Element element) {
        if (element == null) {
            return false;
        }
        var kind = element.getKind();
        var member = (kind == ElementKind.FIELD) || (kind == ElementKind.METHOD);
        return member && !element.getModifiers().contains(Modifier.STATIC) && (element.getEnclosingElement() instanceof TypeElement);
    }

    /**
     * The expressions to replace: the one selected, and where the user chose to replace all, the others whose code is
     * the same and whose type is too, in the expression's method (for a variable) or class, that can be replaced from
     * where they are; in the order they appear.
     */
    private static List<TreePath> occurrences(Kind kind, Selected selected) {
        var context = selected.batch().context;
        var unit = selected.unit();
        var source = selected.source();
        var code = Snippets.normalized(selected.code());
        var scope = (kind == Kind.VARIABLE) ? enclosingBody(selected.expression()) : enclosingClass(selected.expression());
        var found = new ArrayList<TreePath>();
        if (scope == null) {
            return List.of(selected.expression());
        }
        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void unused) {
                if (tree instanceof ExpressionTree) {
                    var path = new TreePath(getCurrentPath(), tree);
                    var start = (int) context.positions.getStartPosition(tree);
                    var end = (int) context.positions.getEndPosition(tree);
                    if ((start >= 0) &&
                        (end > start) &&
                        Snippets.normalized(source.substring(start, end)).equals(code) &&
                        replaceable(kind, selected, path)) {
                        found.add(path);
                        return null;
                    }
                }
                return super.scan(tree, unused);
            }
        }.scan(scope, null);
        if (found.stream().noneMatch(path -> path.getLeaf() == selected.expression().getLeaf())) {
            found.add(selected.expression());
        }
        found.sort(Comparator.comparingLong(path -> context.positions.getStartPosition(path.getLeaf())));
        return found;
    }

    private static boolean replaceable(Kind kind, Selected selected, TreePath path) {
        var type = selected.batch().context.trees.getTypeMirror(path);
        if ((type == null) || !selected.batch().context.types.isSameType(type, selected.type())) {
            return false;
        }
        try {
            valueExpression(selected.batch(), path);
            if (kind == Kind.VARIABLE) {
                anchor(path);
            }
            return true;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    /**
     * The method, lambda or initializer body the expression is in, or null.
     */
    private static TreePath enclosingBody(TreePath expression) {
        for (var at = expression; at.getParentPath() != null; at = at.getParentPath()) {
            var parent = at.getParentPath().getLeaf();
            var bodyOf = (parent instanceof MethodTree) || (parent instanceof LambdaExpressionTree) || (parent instanceof ClassTree);
            if ((at.getLeaf() instanceof BlockTree) && bodyOf) {
                return at;
            }
        }
        return null;
    }

    /**
     * The innermost class with a name the expression is in, or null.
     */
    static TreePath enclosingClass(TreePath path) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if ((at.getLeaf() instanceof ClassTree type) && !type.getSimpleName().isEmpty()) {
                return at;
            }
        }
        return null;
    }

    /**
     * The name suggested for what is extracted, not one already used where it goes.
     */
    private static String suggest(Kind kind, Selected selected) {
        var taken = new HashSet<String>();
        var type = enclosingClass(selected.expression());
        if (type != null) {
            taken.addAll(Snippets.declaredNames(type.getLeaf()));
        }
        var name = Snippets.suggestName(selected.expression(), selected.type(), Set.of());
        if (kind == Kind.CONSTANT) {
            return Snippets.unique(Snippets.constantName(name), taken);
        }
        return Snippets.unique(name, taken);
    }

    private void variable(Selected selected, List<TreePath> occurrences, String name, Snippets.TypeNames names, TextEdits edits) {
        var context = selected.batch().context;
        var unit = selected.unit();
        var source = selected.source();
        var anchor = commonAnchor(occurrences);
        var anchorStart = (int) context.positions.getStartPosition(anchor.getLeaf());
        var declared = declaredType(selected, names);
        var declaration = declared + " " + name + " = " + selected.code() + ";";
        var only = (occurrences.size() == 1) &&
            (anchor.getLeaf() instanceof ExpressionStatementTree statement) &&
            (statement.getExpression() == occurrences.getFirst().getLeaf());
        if (only) {
            var end = (int) context.positions.getEndPosition(occurrences.getFirst().getLeaf());
            edits.replace(anchorStart, end, declared + " " + name + " = " + selected.code());
            return;
        }
        edits.insert(anchorStart, declaration + "\n" + Snippets.indentAt(source, anchorStart));
        for (var occurrence : occurrences) {
            var start = (int) context.positions.getStartPosition(occurrence.getLeaf());
            var end = (int) context.positions.getEndPosition(occurrence.getLeaf());
            edits.replace(start, end, name);
        }
    }

    /**
     * What a new variable is declared with: {@code var}, or its type where {@code var} cannot stand (a lambda or method
     * reference, or a language level older than 10).
     */
    private String declaredType(Selected selected, Snippets.TypeNames names) {
        var leaf = selected.expression().getLeaf();
        var needsType = (leaf instanceof LambdaExpressionTree) ||
            (leaf instanceof MemberReferenceTree) ||
            (analyzer.setup().release() < 10);
        return needsType ? names.of(selected.type()) : "var";
    }

    /**
     * The statement before which a variable for all the occurrences is declared: in the innermost block holding all of
     * them, the statement holding the first.
     */
    private static TreePath commonAnchor(List<TreePath> occurrences) {
        var first = anchor(occurrences.getFirst());
        var candidate = first;
        while (candidate != null) {
            var block = candidate.getParentPath().getLeaf();
            var all = true;
            for (var occurrence : occurrences) {
                if (!within(occurrence, block)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return candidate;
            }
            candidate = outerStatement(candidate);
        }
        return first;
    }

    /**
     * The statement in a block that holds the statement given, one block further out; null at a body's outermost block.
     */
    private static TreePath outerStatement(TreePath statement) {
        for (var at = statement.getParentPath(); at.getParentPath() != null; at = at.getParentPath()) {
            var parent = at.getParentPath().getLeaf();
            if ((parent instanceof MethodTree) || (parent instanceof LambdaExpressionTree) || (parent instanceof ClassTree)) {
                return null;
            }
            if (((parent instanceof BlockTree) || (parent instanceof CaseTree)) && (at.getLeaf() instanceof StatementTree)) {
                return at;
            }
        }
        return null;
    }

    private static boolean within(TreePath path, Tree ancestor) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() == ancestor) {
                return true;
            }
        }
        return false;
    }

    private void constant(Selected selected, List<TreePath> occurrences, String name, Snippets.TypeNames names, TextEdits edits) {
        var type = enclosingClass(selected.expression());
        var classTree = (ClassTree) type.getLeaf();
        var isInterface = classTree.getKind() == Tree.Kind.INTERFACE;
        var modifiers = isInterface ? "" : "private static final ";
        var declaration = modifiers + names.of(selected.type()) + " " + name + " = " + selected.code() + ";";
        insertMember(selected, type, declaration, false, edits);
        replaceAll(selected, occurrences, name, edits);
    }

    private void field(Selected selected, List<TreePath> occurrences, String name, Snippets.TypeNames names, TextEdits edits) {
        var context = selected.batch().context;
        var unit = selected.unit();
        var type = enclosingClass(selected.expression());
        var isStatic = inStaticContext(selected.batch(), selected.expression());
        var typeText = names.of(selected.type());
        var modifiers = isStatic ? "private static " : "private ";
        TreePath anchor;
        try {
            anchor = commonAnchor(occurrences);
        } catch (IllegalArgumentException _) {
            anchor = null;
        }
        if (anchor == null) {
            insertMember(selected, type, modifiers + typeText + " " + name + " = " + selected.code() + ";", true, edits);
            replaceAll(selected, occurrences, name, edits);
            return;
        }
        insertMember(selected, type, modifiers + typeText + " " + name + ";", true, edits);
        var anchorStart = (int) context.positions.getStartPosition(anchor.getLeaf());
        var only = (occurrences.size() == 1) &&
            (anchor.getLeaf() instanceof ExpressionStatementTree statement) &&
            (statement.getExpression() == occurrences.getFirst().getLeaf());
        if (only) {
            var end = (int) context.positions.getEndPosition(occurrences.getFirst().getLeaf());
            edits.replace(anchorStart, end, name + " = " + selected.code());
            return;
        }
        edits.insert(anchorStart, name + " = " + selected.code() + ";\n" + Snippets.indentAt(selected.source(), anchorStart));
        replaceAll(selected, occurrences, name, edits);
    }

    private static void replaceAll(Selected selected, List<TreePath> occurrences, String name, TextEdits edits) {
        var context = selected.batch().context;
        for (var occurrence : occurrences) {
            var start = (int) context.positions.getStartPosition(occurrence.getLeaf());
            var end = (int) context.positions.getEndPosition(occurrence.getLeaf());
            edits.replace(start, end, name);
        }
    }

    /**
     * Whether the expression is in a static method, initializer or field, where an instance field cannot be used.
     */
    static boolean inStaticContext(JavaAnalyzer.Batch batch, TreePath path) {
        for (var at = path; at.getParentPath() != null; at = at.getParentPath()) {
            var leaf = at.getLeaf();
            if (leaf instanceof ClassTree) {
                return false;
            }
            var parent = at.getParentPath().getLeaf();
            if (parent instanceof ClassTree) {
                return switch (leaf) {
                    case MethodTree method -> method.getModifiers().getFlags().contains(Modifier.STATIC);
                    case VariableTree variable -> variable.getModifiers().getFlags().contains(Modifier.STATIC);
                    case BlockTree block -> block.isStatic();
                    default -> false;
                };
            }
        }
        return false;
    }

    /**
     * Inserts a member into a class: a field after the class's last field when {@code afterFields} and it has one, else
     * before its first member (after an enum's constants), on a line of its own, indented as the members are.
     */
    private static void insertMember(Selected selected, TreePath type, String declaration, boolean afterFields, TextEdits edits) {
        insertMember(selected.batch(), selected.unit(), type, declaration, afterFields, edits);
    }

    static void insertMember(JavaAnalyzer.Batch batch,
                             CompilationUnitTree unit,
                             TreePath type,
                             String declaration,
                             boolean afterFields,
                             TextEdits edits) {
        var context = batch.context;
        var source = batch.text(unit);
        var classTree = (ClassTree) type.getLeaf();
        var classStart = (int) context.positions.getStartPosition(classTree);
        var open = source.indexOf('{', Math.max(classStart, (int) context.positions.getEndPosition(classTree.getModifiers())));
        var members = new ArrayList<Tree>();
        Tree lastField = null;
        for (var member : classTree.getMembers()) {
            var start = context.positions.getStartPosition(member);
            if ((start <= open) || isEnumConstant(context, type, member)) {
                if (isEnumConstant(context, type, member)) {
                    lastField = null;
                }
                continue;
            }
            members.add(member);
            if (member instanceof VariableTree) {
                lastField = member;
            }
        }
        var classIndent = Snippets.indentAt(source, classStart);
        var indent = members.isEmpty()
            ? classIndent + Snippets.indentUnit(source)
            : Snippets.indentAt(source, (int) context.positions.getStartPosition(members.getFirst()));
        if (afterFields && (lastField != null)) {
            var end = Snippets.lineEnd(source, (int) context.positions.getEndPosition(lastField));
            edits.insert(end, "\n" + indent + declaration);
            return;
        }
        if (!members.isEmpty()) {
            var first = members.getFirst();
            var at = Snippets.lineStart(source, firstLineOf(context, unit, first, source));
            var blank = (first instanceof VariableTree) ? "" : "\n";
            edits.insert(at, indent + declaration + "\n" + blank);
            return;
        }
        if (classTree.getKind() == Tree.Kind.ENUM) {
            throw new IllegalArgumentException("the enum has only constants: add a member after them first");
        }
        var close = (int) context.positions.getEndPosition(classTree) - 1;
        var lineStart = Snippets.lineStart(source, close);
        if (source.substring(lineStart, close).isBlank()) {
            edits.insert(lineStart, indent + declaration + "\n");
        } else {
            edits.insert(close, "\n" + indent + declaration + "\n" + classIndent);
        }
    }

    /**
     * Where a member's first line is: its doc comment's, if it has one.
     */
    static int firstLineOf(JavaAnalyzer.Context context, CompilationUnitTree unit, Tree member, String source) {
        var start = (int) context.positions.getStartPosition(member);
        var lineStart = Snippets.lineStart(source, start);
        var at = lineStart;
        // Back over a doc or block comment, and annotations, ending on the lines just above.
        while (at > 0) {
            var previousEnd = at - 1;
            var previousStart = Snippets.lineStart(source, previousEnd);
            var line = source.substring(previousStart, previousEnd).strip();
            if (line.endsWith("*/") || line.startsWith("*") || line.startsWith("/**") || line.startsWith("/*") || line.startsWith("@")) {
                at = previousStart;
                if (line.startsWith("/**") || line.startsWith("/*")) {
                    break;
                }
            } else {
                break;
            }
        }
        return at;
    }

    private static boolean isEnumConstant(JavaAnalyzer.Context context, TreePath type, Tree member) {
        if (!(member instanceof VariableTree)) {
            return false;
        }
        var element = context.trees.getElement(new TreePath(type, member));
        return (element != null) && (element.getKind() == ElementKind.ENUM_CONSTANT);
    }
}
