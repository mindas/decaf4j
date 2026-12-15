package decaf4j.analysis;

import static decaf4j.analysis.Inspector.fix;
import static decaf4j.analysis.Inspector.strip;

import com.sun.source.tree.ArrayAccessTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConstantCaseLabelTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DefaultCaseLabelTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.tree.YieldTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import decaf4j.analysis.FileAnalysis.Edit;
import decaf4j.analysis.FileAnalysis.Fix;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;

/**
 * The inspections of code style and of code that newer Java says more plainly: operators that read wrongly, names
 * spelled out in full, a field that can be final, a switch that can use arrows, a loop that can be a for-each.
 * {@link Inspector} calls each at the trees it is about.
 */
final class StyleChecks {

    private final Inspector in;

    /**
     * The local {@code StringBuffer}s, by their variables, and those that are passed somewhere, which keep it.
     */
    private final Map<Element, VariableTree> buffers = new LinkedHashMap<>();

    private final Set<Element> escapedBuffers = new HashSet<>();

    StyleChecks(Inspector in) {
        this.in = in;
    }

    /**
     * {@code a && b || c}: the {@code &&} put in parentheses.
     */
    void checkMixedOperators(BinaryTree tree) {
        if (!in.on(Inspection.MIXED_OPERATORS) || (tree.getKind() != Tree.Kind.CONDITIONAL_OR)) {
            return;
        }
        var edits = new ArrayList<Edit>();
        for (var operand : List.of(tree.getLeftOperand(), tree.getRightOperand())) {
            if ((operand instanceof BinaryTree inner) && (inner.getKind() == Tree.Kind.CONDITIONAL_AND)) {
                edits.add(in.edit(in.start(operand), in.start(operand), "("));
                edits.add(in.edit(in.end(operand), in.end(operand), ")"));
            }
        }
        if (edits.isEmpty()) {
            return;
        }
        var fix = new Fix("Put && in parentheses", edits);
        in.report(Inspection.MIXED_OPERATORS, in.start(tree), in.end(tree), "&& and || together, without parentheses", List.of(fix));
    }

    /**
     * {@code java.util.List} in code, which an import would let be {@code List}.
     */
    void checkQualifiedName(MemberSelectTree tree, Element element) {
        if (!in.on(Inspection.QUALIFIED_NAME) ||
            !(element instanceof TypeElement type) ||
            !(in.elementOf(tree.getExpression()) instanceof PackageElement) ||
            !in.hasPosition(tree)) {
            return;
        }
        var edits = new ArrayList<Edit>();
        var name = in.nameFor(type, edits);
        if (name == null) {
            return;
        }
        edits.add(in.edit(in.start(tree), in.end(tree), name));
        var title = edits.size() > 1 ? "Import " + type.getQualifiedName() : "Replace with " + name;
        var message = type.getQualifiedName() + " can be " + name;
        in.report(Inspection.QUALIFIED_NAME, in.start(tree), in.end(tree), message, List.of(new Fix(title, edits)));
    }

    /**
     * {@code 10l}, which reads as 101.
     */
    void checkLongSuffix(LiteralTree tree) {
        if (!in.on(Inspection.LOWERCASE_LONG) || (tree.getKind() != Tree.Kind.LONG_LITERAL) || !in.hasPosition(tree)) {
            return;
        }
        var end = in.end(tree);
        if (in.text.charAt(end - 1) != 'l') {
            return;
        }
        var fix = fix("Replace l with L", in.edit(end - 1, end, "L"));
        in.report(Inspection.LOWERCASE_LONG, in.start(tree), end, "The long suffix l looks like the digit 1", List.of(fix));
    }

    /**
     * {@code if (c) { return a; } else { ... }}: the else taken away and its block unindented, as the if leaves anyway.
     */
    void checkRedundantElse(IfTree tree) {
        if (!in.on(Inspection.REDUNDANT_ELSE) ||
            !(tree.getElseStatement() instanceof BlockTree otherwise) ||
            !(in.getCurrentPath().getParentPath().getLeaf() instanceof BlockTree parent) ||
            !jumps(tree.getThenStatement()) ||
            !in.hasPosition(otherwise)) {
            return;
        }
        var between = in.text.substring(in.end(tree.getThenStatement()), in.start(otherwise)).strip();
        if (!between.equals("else") || clashes(otherwise, parent, tree)) {
            return;
        }
        var interior = in.text.substring(in.start(otherwise) + 1, in.end(otherwise) - 1);
        var lines = new ArrayList<>(List.of(interior.split("\n", -1)));
        if (!lines.isEmpty() && lines.getFirst().isBlank()) {
            lines.removeFirst();
        }
        while (!lines.isEmpty() && lines.getLast().isBlank()) {
            lines.removeLast();
        }
        var replacement = "";
        if (!lines.isEmpty()) {
            var ifIndent = in.indentAt(in.start(tree));
            var innerIndent = otherwise.getStatements().isEmpty() ? ifIndent : in.indentAt(in.start(otherwise.getStatements().getFirst()));
            var unit = innerIndent.startsWith(ifIndent) ? innerIndent.substring(ifIndent.length()) : "";
            replacement = "\n" + Inspector.dedent("\n" + String.join("\n", lines), unit).substring(1);
        }
        var elseAt = in.text.indexOf("else", in.end(tree.getThenStatement()));
        var fix = fix("Remove the else", in.edit(in.end(tree.getThenStatement()), in.end(otherwise), replacement));
        var message = "The else is not needed: the if always leaves";
        in.report(Inspection.REDUNDANT_ELSE, elseAt, elseAt + "else".length(), message, List.of(fix));
    }

    /**
     * Whether a statement always ends in a jump out: a return, throw, break or continue as its last statement.
     */
    private static boolean jumps(StatementTree statement) {
        var last = statement;
        if (statement instanceof BlockTree block) {
            if (block.getStatements().isEmpty()) {
                return false;
            }
            last = block.getStatements().getLast();
        }
        return (last instanceof ReturnTree) ||
            (last instanceof ThrowTree) ||
            (last instanceof BreakTree) ||
            (last instanceof ContinueTree) ||
            (last instanceof YieldTree);
    }

    /**
     * Whether a name the else block declares is declared again after the if, where it would then clash.
     */
    private static boolean clashes(BlockTree otherwise, BlockTree parent, IfTree tree) {
        var names = new HashSet<String>();
        for (var statement : otherwise.getStatements()) {
            if (statement instanceof VariableTree variable) {
                names.add(variable.getName().toString());
            } else if (statement instanceof ClassTree type) {
                names.add(type.getSimpleName().toString());
            }
        }
        var after = false;
        for (var statement : parent.getStatements()) {
            if (statement == tree) {
                after = true;
            } else if (after && (statement instanceof VariableTree variable) && names.contains(variable.getName().toString())) {
                return true;
            } else if (after && (statement instanceof ClassTree type) && names.contains(type.getSimpleName().toString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code s += x} (or {@code s = s + x}) on a string declared outside the loop the statement is in.
     */
    void checkConcatenationInLoop(ExpressionTree tree, ExpressionTree variable, ExpressionTree value) {
        if (!in.on(Inspection.STRING_CONCAT_IN_LOOP) || !in.isClass(in.typeOf(variable), "java.lang.String")) {
            return;
        }
        var element = in.elementOf(variable);
        if (element == null) {
            return;
        }
        if (value != null) {
            var first = strip(value);
            while ((first instanceof BinaryTree sum) && (sum.getKind() == Tree.Kind.PLUS)) {
                first = strip(sum.getLeftOperand());
            }
            if ((first == strip(value)) || (in.elementOf(first) != element)) {
                return;
            }
        }
        Tree loop = null;
        for (var path = in.getCurrentPath(); path != null; path = path.getParentPath()) {
            var leaf = path.getLeaf();
            if (leaf instanceof MethodTree || leaf instanceof LambdaExpressionTree || leaf instanceof ClassTree) {
                break;
            }
            if ((leaf instanceof ForLoopTree) ||
                (leaf instanceof EnhancedForLoopTree) ||
                (leaf instanceof WhileLoopTree) ||
                (leaf instanceof DoWhileLoopTree)) {
                loop = leaf;
            }
        }
        if (loop == null) {
            return;
        }
        if (element.getKind() == ElementKind.LOCAL_VARIABLE) {
            var declaration = in.locals.get(element);
            if ((declaration == null) || (in.start(declaration) > in.start(loop))) {
                return;
            }
        } else if (element.getKind() != ElementKind.FIELD) {
            return;
        }
        var message = "A string built with + in a loop is copied each time: a StringBuilder is not";
        in.report(Inspection.STRING_CONCAT_IN_LOOP, in.start(tree), in.end(tree), message, List.of());
    }

    /**
     * A local variable that a new {@code StringBuffer} is put in, which may become a {@code StringBuilder}.
     */
    void checkBufferDeclaration(VariableTree tree, Element element) {
        if (!in.on(Inspection.STRING_BUFFER) ||
            (tree.getInitializer() == null) ||
            !(strip(tree.getInitializer()) instanceof NewClassTree created) ||
            (created.getClassBody() != null) ||
            !in.isClass(in.typeOf(created), "java.lang.StringBuffer") ||
            !in.hasPosition(created.getIdentifier())) {
            return;
        }
        var declared = tree.getType();
        if (in.hasPosition(declared) && !in.text(declared).equals("var") && !in.text(declared).endsWith("StringBuffer")) {
            return;
        }
        buffers.put(element, tree);
    }

    /**
     * A use of a local {@code StringBuffer}: the buffer stays inside the method while it is only called, its calls
     * chained or their result something else (a string, a length); anything else lets it out.
     */
    void checkBufferUse(Element element) {
        if (!buffers.containsKey(element)) {
            return;
        }
        var path = in.getCurrentPath();
        var node = path.getLeaf();
        var parent = path.getParentPath();
        while ((parent.getLeaf() instanceof MemberSelectTree select) &&
            (select.getExpression() == node) &&
            (parent.getParentPath().getLeaf() instanceof MethodInvocationTree call) &&
            (call.getMethodSelect() == select)) {
            if (!in.isClass(in.context.trees.getTypeMirror(parent.getParentPath()), "java.lang.StringBuffer")) {
                return;
            }
            node = call;
            parent = parent.getParentPath().getParentPath();
        }
        if ((node != path.getLeaf()) && (parent.getLeaf() instanceof ExpressionStatementTree)) {
            return;
        }
        escapedBuffers.add(element);
    }

    void reportStringBuffers() {
        for (var entry : buffers.entrySet()) {
            if (escapedBuffers.contains(entry.getKey())) {
                continue;
            }
            var tree = entry.getValue();
            var created = (NewClassTree) strip(tree.getInitializer());
            var type = created.getIdentifier();
            var edits = new ArrayList<Edit>();
            var declared = tree.getType();
            if (in.hasPosition(declared) && in.text(declared).endsWith("StringBuffer")) {
                edits.add(in.edit(in.end(declared) - "StringBuffer".length(), in.end(declared), "StringBuilder"));
            }
            edits.add(in.edit(in.end(type) - "StringBuffer".length(), in.end(type), "StringBuilder"));
            var message = tree.getName() + " stays in the method, so StringBuffer's locking is not needed";
            var fix = new Fix("Replace with StringBuilder", edits);
            in.report(Inspection.STRING_BUFFER, in.start(type), in.end(type), message, List.of(fix));
        }
    }

    /**
     * {@code for (int i = 0; i < names.length; i++)} that only reads {@code names[i]} becomes
     * {@code for (var name : names)}; the same for a list's {@code get(i)}.
     */
    void checkForEach(ForLoopTree tree) {
        if (!in.on(Inspection.FOR_EACH) ||
            (tree.getInitializer().size() != 1) ||
            !(tree.getInitializer().getFirst() instanceof VariableTree index) ||
            (index.getInitializer() == null) ||
            !Inspector.isZero(strip(index.getInitializer())) ||
            (tree.getUpdate().size() != 1) ||
            !(strip(tree.getCondition()) instanceof BinaryTree condition) ||
            (condition.getKind() != Tree.Kind.LESS_THAN) ||
            !(strip(condition.getLeftOperand()) instanceof IdentifierTree bound) ||
            !bound.getName().contentEquals(index.getName()) ||
            !increments(tree.getUpdate().getFirst().getExpression(), index.getName().toString()) ||
            !in.hasPosition(tree.getStatement())) {
            return;
        }
        var indexElement = in.elementOf(index);
        var limit = strip(condition.getRightOperand());
        ExpressionTree elements;
        boolean list;
        if ((limit instanceof MemberSelectTree length) &&
            length.getIdentifier().contentEquals("length") &&
            (in.typeOf(length.getExpression()) instanceof ArrayType)) {
            elements = strip(length.getExpression());
            list = false;
        } else if ((limit instanceof MethodInvocationTree size) &&
            size.getArguments().isEmpty() &&
            (size.getMethodSelect() instanceof MemberSelectTree sizeSelect) &&
            sizeSelect.getIdentifier().contentEquals("size") &&
            in.isSubtype(in.typeOf(sizeSelect.getExpression()), "java.util.List") &&
            (in.typeOf(sizeSelect.getExpression()) instanceof DeclaredType declared) &&
            !declared.getTypeArguments().isEmpty()) {
            elements = strip(sizeSelect.getExpression());
            list = true;
        } else {
            return;
        }
        if ((indexElement == null) || !plain(elements)) {
            return;
        }
        var elementsText = in.text(elements);
        var uses = elementUses(tree.getStatement(), indexElement, elementsText, list);
        if ((uses == null) || uses.isEmpty()) {
            return;
        }
        var name = elementName(elements);
        if (name == null) {
            return;
        }
        var close = in.text.lastIndexOf(')', in.start(tree.getStatement()));
        var edits = new ArrayList<Edit>();
        edits.add(in.edit(in.start(tree), close + 1, "for (var " + name + " : " + elementsText + ")"));
        for (var use : uses) {
            edits.add(in.edit(in.start(use), in.end(use), name));
        }
        var message = "The loop only reads " + elementsText + "'s elements: it can be a for-each loop";
        var fix = new Fix("Replace with for-each", edits);
        in.report(Inspection.FOR_EACH, in.start(tree), in.start(tree) + "for".length(), message, List.of(fix));
    }

    private static boolean increments(ExpressionTree update, String index) {
        return switch (strip(update)) {
            case UnaryTree unary when (unary.getKind() == Tree.Kind.POSTFIX_INCREMENT) || (unary.getKind() == Tree.Kind.PREFIX_INCREMENT) ->
                (strip(unary.getExpression()) instanceof IdentifierTree name) && name.getName().contentEquals(index);
            case CompoundAssignmentTree add when add.getKind() == Tree.Kind.PLUS_ASSIGNMENT ->
                (strip(add.getVariable()) instanceof IdentifierTree name) &&
                    name.getName().contentEquals(index) &&
                    Integer.valueOf(1).equals((strip(add.getExpression()) instanceof LiteralTree one) ? one.getValue() : null);
            default -> false;
        };
    }

    private static boolean plain(ExpressionTree tree) {
        return switch (tree) {
            case IdentifierTree _ -> true;
            case MemberSelectTree select -> plain(strip(select.getExpression()));
            default -> false;
        };
    }

    /**
     * The places in a loop's body that read element {@code i} ({@code names[i]}, {@code names.get(i)}), or null when
     * the body uses the index otherwise, writes an element, or changes the list or the variable.
     */
    private List<Tree> elementUses(StatementTree body, Element index, String elements, boolean list) {
        var uses = new ArrayList<Tree>();
        var refused = new boolean[1];
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree identifier, Void unused) {
                if (in.context.trees.getElement(getCurrentPath()) == index) {
                    var use = elementRead(getCurrentPath(), elements, list);
                    if (use == null) {
                        refused[0] = true;
                    } else {
                        uses.add(use);
                    }
                }
                return super.visitIdentifier(identifier, unused);
            }

            @Override
            public Void visitAssignment(AssignmentTree assignment, Void unused) {
                if (in.text(strip(assignment.getVariable())).equals(elements)) {
                    refused[0] = true;
                }
                return super.visitAssignment(assignment, unused);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                if (list &&
                    (call.getMethodSelect() instanceof MemberSelectTree select) &&
                    in.text(strip(select.getExpression())).equals(elements) &&
                    !select.getIdentifier().contentEquals("get")) {
                    refused[0] = true;
                }
                return super.visitMethodInvocation(call, unused);
            }
        }.scan(new TreePath(in.getCurrentPath(), body), null);
        return refused[0] ? null : uses;
    }

    /**
     * The {@code names[i]} or {@code names.get(i)} that the index at {@code path} is in, when it only reads it; or null.
     */
    private Tree elementRead(TreePath path, String elements, boolean list) {
        var index = path.getLeaf();
        var parentPath = path.getParentPath();
        var parent = parentPath.getLeaf();
        if (!list &&
            (parent instanceof ArrayAccessTree access) &&
            (access.getIndex() == index) &&
            in.text(strip(access.getExpression())).equals(elements)) {
            var above = parentPath.getParentPath().getLeaf();
            var written = switch (above) {
                case AssignmentTree assignment -> assignment.getVariable() == access;
                case CompoundAssignmentTree assignment -> assignment.getVariable() == access;
                case UnaryTree unary -> switch (unary.getKind()) {
                    case PREFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_INCREMENT, POSTFIX_DECREMENT -> true;
                    default -> false;
                };
                default -> false;
            };
            return written ? null : access;
        }
        if (list &&
            (parent instanceof MethodInvocationTree call) &&
            (call.getArguments().size() == 1) &&
            (call.getArguments().getFirst() == index) &&
            (call.getMethodSelect() instanceof MemberSelectTree select) &&
            select.getIdentifier().contentEquals("get") &&
            in.text(strip(select.getExpression())).equals(elements)) {
            return call;
        }
        return null;
    }

    /**
     * A name for the loop's element: the singular of the array's or list's name ({@code shops} gives {@code shop}),
     * else {@code element}, numbered when the method already has that name.
     */
    private String elementName(ExpressionTree elements) {
        var plural = switch (elements) {
            case IdentifierTree identifier -> identifier.getName().toString();
            case MemberSelectTree select -> select.getIdentifier().toString();
            default -> "";
        };
        var base = singular(plural);
        if ((base == null) || SourceVersion.isKeyword(base) || base.equals(plural)) {
            base = "element";
        }
        var scopeStart = 0;
        var scopeEnd = in.text.length();
        for (var path = in.getCurrentPath(); path != null; path = path.getParentPath()) {
            if (path.getLeaf() instanceof MethodTree || path.getLeaf() instanceof ClassTree) {
                scopeStart = in.start(path.getLeaf());
                scopeEnd = in.end(path.getLeaf());
                break;
            }
        }
        var scope = in.text.substring(scopeStart, scopeEnd);
        for (var n = 1; n < 100; n++) {
            var candidate = (n == 1) ? base : base + n;
            if (!Pattern.compile("\\b" + candidate + "\\b").matcher(scope).find()) {
                return candidate;
            }
        }
        return null;
    }

    private static String singular(String plural) {
        if (plural.endsWith("ies") && (plural.length() > 3)) {
            return plural.substring(0, plural.length() - 3) + "y";
        }
        if (plural.matches(".*(ss|x|ch|sh)es")) {
            return plural.substring(0, plural.length() - 2);
        }
        if (plural.endsWith("s") && !plural.endsWith("ss") && (plural.length() > 1)) {
            return plural.substring(0, plural.length() - 1);
        }
        return null;
    }

    /**
     * A switch statement whose cases each end in {@code break} (or leave otherwise), which can use {@code case X ->}.
     */
    void checkSwitchArrows(SwitchTree tree) {
        var cases = tree.getCases();
        if (!in.on(Inspection.SWITCH_ARROWS) || cases.isEmpty() || !in.hasPosition(cases.getFirst())) {
            return;
        }
        var groups = new ArrayList<String>();
        var labels = new ArrayList<String>();
        var bodies = new ArrayList<int[]>();
        var declared = new ArrayList<Set<String>>();
        var caseIndent = in.indentAt(in.start(cases.getFirst()));
        var lastEnd = -1;
        for (var i = 0; i < cases.size(); i++) {
            var group = cases.get(i);
            if ((group.getCaseKind() != CaseTree.CaseKind.STATEMENT) || (group.getGuard() != null) || !in.hasPosition(group)) {
                return;
            }
            var colonFrom = in.start(group);
            for (var label : group.getLabels()) {
                switch (label) {
                    case ConstantCaseLabelTree constant -> {
                        labels.add(in.text(constant.getConstantExpression()));
                        colonFrom = in.end(constant.getConstantExpression());
                    }
                    case DefaultCaseLabelTree _ -> labels.add("default");
                    default -> {
                        return;
                    }
                }
            }
            var statements = group.getStatements();
            var last = i == cases.size() - 1;
            if (statements.isEmpty() && !last) {
                continue;
            }
            var colon = in.text.indexOf(':', colonFrom);
            if ((colon < 0) || (!statements.isEmpty() && !in.text.substring(colon + 1, in.start(statements.getFirst())).isBlank())) {
                return;
            }
            var body = new ArrayList<StatementTree>(statements);
            if (!body.isEmpty() && (body.getLast() instanceof BreakTree jump) && (jump.getLabel() == null)) {
                body.removeLast();
                var before = body.isEmpty() ? colon + 1 : in.end(body.getLast());
                if (!in.text.substring(before, in.start(jump)).isBlank()) {
                    return;
                }
            } else if (!body.isEmpty() && !last && !leaves(body.getLast())) {
                return;
            }
            if (!last && !statements.isEmpty() && !in.text.substring(in.end(statements.getLast()), in.start(cases.get(i + 1))).isBlank()) {
                return;
            }
            if (breaksOut(body)) {
                return;
            }
            var names = new HashSet<String>();
            for (var statement : body) {
                if (statement instanceof VariableTree variable) {
                    names.add(variable.getName().toString());
                }
            }
            declared.add(names);
            var label = arrowLabel(labels);
            labels.clear();
            if (body.isEmpty()) {
                groups.add(label + " -> {\n" + caseIndent + "}");
                bodies.add(new int[] {0, 0});
            } else {
                var from = in.start(body.getFirst());
                var to = in.end(body.getLast());
                bodies.add(new int[] {from, to});
                var only = body.getFirst();
                var code = in.text.substring(from, to);
                var simple = (only instanceof ExpressionStatementTree) || (only instanceof ThrowTree);
                if ((body.size() == 1) && simple && !code.contains("\n")) {
                    groups.add(label + " -> " + code);
                } else {
                    var ownLine = in.text.substring(colon + 1, from).contains("\n");
                    var innerIndent = ownLine ? in.indentAt(from) : caseIndent + "    ";
                    groups.add(label + " -> {\n" + innerIndent + code + "\n" + caseIndent + "}");
                }
            }
            lastEnd = statements.isEmpty() ? in.end(group) : in.end(statements.getLast());
        }
        if ((lastEnd < 0) || sharesVariables(declared, bodies)) {
            return;
        }
        var fix = fix("Replace with arrow cases", in.edit(in.start(cases.getFirst()), lastEnd, String.join("\n" + caseIndent, groups)));
        var message = "The switch can use arrow cases";
        in.report(Inspection.SWITCH_ARROWS, in.start(tree), in.start(tree) + "switch".length(), message, List.of(fix));
    }

    private static String arrowLabel(List<String> labels) {
        if (labels.contains("default")) {
            return labels.contains("null") ? "case null, default" : "default";
        }
        return "case " + String.join(", ", labels);
    }

    private static boolean leaves(StatementTree statement) {
        return (statement instanceof ReturnTree) ||
            (statement instanceof ThrowTree) ||
            (statement instanceof ContinueTree) ||
            (statement instanceof YieldTree) ||
            ((statement instanceof BreakTree jump) && (jump.getLabel() != null));
    }

    /**
     * Whether a case's statements break out of the switch other than at their end, which an arrow case cannot.
     */
    private static boolean breaksOut(List<StatementTree> body) {
        var found = new boolean[1];
        var scanner = new TreeScanner<Void, Void>() {
            @Override
            public Void visitBreak(BreakTree jump, Void unused) {
                if (jump.getLabel() == null) {
                    found[0] = true;
                }
                return null;
            }

            @Override
            public Void visitForLoop(ForLoopTree loop, Void unused) {
                return null;
            }

            @Override
            public Void visitEnhancedForLoop(EnhancedForLoopTree loop, Void unused) {
                return null;
            }

            @Override
            public Void visitWhileLoop(WhileLoopTree loop, Void unused) {
                return null;
            }

            @Override
            public Void visitDoWhileLoop(DoWhileLoopTree loop, Void unused) {
                return null;
            }

            @Override
            public Void visitSwitch(SwitchTree inner, Void unused) {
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
        };
        for (var statement : body) {
            scanner.scan(statement, null);
        }
        return found[0];
    }

    /**
     * Whether a variable one case declares is used in another, which can see it in a switch of colons but not of arrows.
     */
    private boolean sharesVariables(List<Set<String>> declared, List<int[]> bodies) {
        for (var i = 0; i < declared.size(); i++) {
            for (var name : declared.get(i)) {
                var word = Pattern.compile("\\b" + Pattern.quote(name) + "\\b");
                for (var j = 0; j < bodies.size(); j++) {
                    if ((j != i) && word.matcher(in.text.substring(bodies.get(j)[0], bodies.get(j)[1])).find()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
