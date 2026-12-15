package decaf4j.analysis;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.SwitchExpressionTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.tree.YieldTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Extract Method (Ctrl+Alt+M), as IntelliJ IDEA's: the statements selected, which must be whole statements of one
 * block, or the expression selected, become a private method after the one they are in, and a call of it takes their
 * place. The locals and parameters they use that are declared before them become its parameters, in the order they are
 * first used; a value they give that the code after them uses (a local they declare, or one they assign) is returned
 * and assigned where the call is, so there can be only one. It is static where the code is in a static context, throws
 * the checked exceptions the code throws and does not catch, and has the type parameters of its method when it uses
 * them. A {@code return} in the statements, or a {@code break}, {@code continue} or {@code yield} that leaves them, is
 * refused, as a method cannot do it for its caller.
 */
public final class ExtractMethod {

    /**
     * What extracting the selection would make, for the dialog: the new method's signature with the name suggested, and
     * that name.
     */
    public value record Proposal(String signature, String suggestedName) {
    }

    private static final String SUGGESTED = "extracted";

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final BooleanSupplier cancelled;

    ExtractMethod(JavaAnalyzer analyzer, Path file, String text, Map<Path, String> unsaved, BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.cancelled = cancelled;
    }

    /**
     * A variable the code uses or gives: its element and name.
     */
    private value record Variable(Element element, String name) {
    }

    /**
     * What the selection is and what the new method needs.
     */
    private value record Plan(JavaAnalyzer.Batch batch,
                              CompilationUnitTree unit,
                              List<TreePath> statements,
                              TreePath expression,
                              TreePath method,
                              TreePath type,
                              List<Variable> parameters,
                              Variable output,
                              boolean outputDeclaredInside,
                              boolean outputPassedIn,
                              boolean isStatic,
                              List<TypeMirror> thrown,
                              TypeMirror expressionType,
                              String typeParameters) {

        String source() {
            return batch.text(unit);
        }

        int start() {
            var first = (expression != null) ? expression.getLeaf() : statements.getFirst().getLeaf();
            return (int) batch.context.positions.getStartPosition(first);
        }

        int end() {
            var last = (expression != null) ? expression.getLeaf() : statements.getLast().getLeaf();
            return (int) batch.context.positions.getEndPosition(last);
        }
    }

    Proposal propose(Pos start, Pos end) throws IOException {
        var plan = plan(start, end);
        return new Proposal(signature(plan, SUGGESTED, new Snippets.TypeNames(plan.unit())), SUGGESTED);
    }

    Refactoring extract(Pos start, Pos end, String name) throws IOException {
        if (!SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)) {
            throw new IllegalArgumentException("“" + name + "” is not a Java name");
        }
        var plan = plan(start, end);
        var source = plan.source();
        var context = plan.batch().context;
        var names = new Snippets.TypeNames(plan.unit());
        var edits = new TextEdits(source);
        var unit = Snippets.indentUnit(source);
        var methodStart = (int) context.positions.getStartPosition(plan.method().getLeaf());
        var memberIndent = Snippets.indentAt(source, methodStart);
        var bodyIndent = memberIndent + unit;
        var arguments = String.join(", ", plan.parameters().stream().map(Variable::name).toList());
        var call = name + "(" + arguments + ")";
        String body;
        if (plan.expression() != null) {
            var code = source.substring(plan.start(), plan.end());
            var isVoid = plan.expressionType().getKind() == TypeKind.VOID;
            body = bodyIndent + (isVoid ? code + ";" : "return " + code + ";");
            edits.replace(plan.start(), plan.end(), call);
        } else {
            var from = Snippets.lineStart(source, plan.start());
            var code = source.substring(from, plan.end());
            var shared = Snippets.indentAt(source, plan.start());
            var lines = new ArrayList<String>();
            if ((plan.output() != null) && !plan.outputDeclaredInside() && !plan.outputPassedIn()) {
                lines.add(bodyIndent + names.of(plan.output().element().asType()) + " " + plan.output().name() + ";");
            }
            lines.add(Snippets.reindent(code, shared, bodyIndent));
            if (plan.output() != null) {
                lines.add(bodyIndent + "return " + plan.output().name() + ";");
            }
            body = String.join("\n", lines);
            String replacement;
            if (plan.output() == null) {
                replacement = call + ";";
            } else if (plan.outputDeclaredInside()) {
                var declared = (analyzer.setup().release() >= 10) ? "var" : names.of(plan.output().element().asType());
                replacement = declared + " " + plan.output().name() + " = " + call + ";";
            } else {
                replacement = plan.output().name() + " = " + call + ";";
            }
            edits.replace(from, plan.end(), shared + replacement);
        }
        var signature = signature(plan, name, names);
        var methodEnd = Snippets.lineEnd(source, (int) context.positions.getEndPosition(plan.method().getLeaf()));
        edits.insert(methodEnd, "\n\n" + memberIndent + signature + " {\n" + body + "\n" + memberIndent + "}");
        names.addImports(edits);
        var change = edits.change(file, null);
        var refactoring = new Refactoring("Extract method " + name, List.of(change), List.of());
        var conflicts = Refactorings.newErrors(analyzer, plan.batch(), unsaved, List.of(change), message -> message, cancelled);
        return refactoring.withConflicts(conflicts);
    }

    private static String signature(Plan plan, String name, Snippets.TypeNames names) {
        var signature = new StringBuilder("private ");
        if (plan.isStatic()) {
            signature.append("static ");
        }
        if (!plan.typeParameters().isEmpty()) {
            signature.append(plan.typeParameters()).append(' ');
        }
        if (plan.expression() != null) {
            signature.append(names.of(plan.expressionType()));
        } else if (plan.output() != null) {
            signature.append(names.of(plan.output().element().asType()));
        } else {
            signature.append("void");
        }
        signature.append(' ').append(name).append('(');
        var parameters = new ArrayList<String>();
        for (var parameter : plan.parameters()) {
            parameters.add(names.of(parameter.element().asType()) + " " + parameter.name());
        }
        signature.append(String.join(", ", parameters)).append(')');
        if (!plan.thrown().isEmpty()) {
            signature.append(" throws ").append(String.join(", ", plan.thrown().stream().map(names::of).toList()));
        }
        return signature.toString();
    }

    private Plan plan(Pos start, Pos end) throws IOException {
        var batch = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var unit = batch.unit(file);
        var lines = batch.context.lines(unit);
        var from = lines.offset(start);
        var to = lines.offset(end);
        if (from == to) {
            throw new IllegalArgumentException("select the statements or the expression to extract");
        }
        var statements = statements(batch, unit, from, to);
        TreePath expression = null;
        TypeMirror expressionType = null;
        if (statements.isEmpty()) {
            try {
                expression = Extract.expressionAt(batch, unit, from, to);
            } catch (IllegalArgumentException _) {
                throw new IllegalArgumentException("select whole statements of one block, or a whole expression");
            }
            expressionType = batch.context.trees.getTypeMirror(expression);
            var isVoid = (expressionType != null) && (expressionType.getKind() == TypeKind.VOID);
            if ((expressionType == null) || (!isVoid && Snippets.isVoidOrError(expressionType))) {
                throw new IllegalArgumentException("the expression has no type a method can return");
            }
            if (isVoid && !(expression.getParentPath().getLeaf() instanceof ExpressionStatementTree)) {
                throw new IllegalArgumentException("the expression gives nothing");
            }
        }
        var first = (expression != null) ? expression : statements.getFirst();
        var method = enclosingMethod(first);
        var type = Extract.enclosingClass(first);
        if ((method == null) || (type == null)) {
            throw new IllegalArgumentException("the code is not in a method");
        }
        var plan = new Plan(
            batch,
            unit,
            statements,
            expression,
            method,
            type,
            List.of(),
            null,
            false,
            false,
            false,
            List.of(),
            expressionType,
            ""
        );
        checkFlow(plan);
        return variables(plan);
    }

    /**
     * The statements of one block that the selection covers exactly, spaces and line breaks around them aside; none
     * when it covers no such run.
     */
    private static List<TreePath> statements(JavaAnalyzer.Batch batch, CompilationUnitTree unit, int from, int to) {
        var source = batch.text(unit);
        var start = from;
        var end = to;
        while ((start < end) && Character.isWhitespace(source.charAt(start))) {
            start++;
        }
        while ((end > start) && Character.isWhitespace(source.charAt(end - 1))) {
            end--;
        }
        var selectedStart = start;
        var selectedEnd = end;
        var found = new ArrayList<TreePath>();
        var positions = batch.context.positions;
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitBlock(BlockTree block, Void unused) {
                run(block.getStatements());
                return super.visitBlock(block, unused);
            }

            @Override
            public Void visitCase(CaseTree caseTree, Void unused) {
                if (caseTree.getStatements() != null) {
                    run(caseTree.getStatements());
                }
                return super.visitCase(caseTree, unused);
            }

            private void run(List<? extends StatementTree> statements) {
                if (!found.isEmpty()) {
                    return;
                }
                var firstIndex = -1;
                for (var i = 0; i < statements.size(); i++) {
                    var statement = statements.get(i);
                    if (positions.getStartPosition(statement) == selectedStart) {
                        firstIndex = i;
                    }
                    if ((firstIndex >= 0) && (positions.getEndPosition(statement) == selectedEnd)) {
                        for (var j = firstIndex; j <= i; j++) {
                            found.add(new TreePath(getCurrentPath(), statements.get(j)));
                        }
                        return;
                    }
                }
            }
        }.scan(unit, null);
        return found;
    }

    private static TreePath enclosingMethod(TreePath path) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() instanceof MethodTree) {
                return at;
            }
            if (at.getLeaf() instanceof ClassTree) {
                return null;
            }
        }
        return null;
    }

    /**
     * Refuses code whose control flow leaves it other than by its end: a {@code return}, or a {@code break},
     * {@code continue} or {@code yield} whose target is outside it.
     */
    private static void checkFlow(Plan plan) {
        if (plan.expression() != null) {
            return;
        }
        var selected = plan.statements().stream().map(TreePath::getLeaf).toList();
        for (var statement : plan.statements()) {
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitReturn(ReturnTree returned, Void unused) {
                    throw new IllegalArgumentException("the statements return from their method: a method cannot do that for its caller");
                }

                @Override
                public Void visitBreak(BreakTree broken, Void unused) {
                    var label = (broken.getLabel() == null) ? null : broken.getLabel().toString();
                    if (!targetInside(getCurrentPath(), label, true, selected)) {
                        throw new IllegalArgumentException("a break in the statements leaves them");
                    }
                    return null;
                }

                @Override
                public Void visitContinue(ContinueTree continued, Void unused) {
                    var label = (continued.getLabel() == null) ? null : continued.getLabel().toString();
                    if (!targetInside(getCurrentPath(), label, false, selected)) {
                        throw new IllegalArgumentException("a continue in the statements leaves them");
                    }
                    return null;
                }

                @Override
                public Void visitYield(YieldTree yielded, Void unused) {
                    if (!targetInside(getCurrentPath(), null, true, selected)) {
                        throw new IllegalArgumentException("a yield in the statements leaves them");
                    }
                    return super.visitYield(yielded, unused);
                }

                @Override
                public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                    return null;
                }

                @Override
                public Void visitClass(ClassTree type, Void unused) {
                    return null;
                }
            }.scan(statement, null);
        }
    }

    /**
     * Whether the statement a jump goes to is inside the selected statements: the label's statement, or the innermost
     * loop (or switch, for a {@code break} or {@code yield}), found before the top of the selection.
     */
    private static boolean targetInside(TreePath jump, String label, boolean switches, List<Tree> selected) {
        for (var at = jump.getParentPath(); at != null; at = at.getParentPath()) {
            var leaf = at.getLeaf();
            var target = (label != null)
                ? (leaf instanceof LabeledStatementTree labeled) && labeled.getLabel().contentEquals(label)
                : isLoop(leaf) || (switches && ((leaf instanceof SwitchTree) || (leaf instanceof SwitchExpressionTree)));
            if (target) {
                return true;
            }
            if (selected.contains(leaf)) {
                return false;
            }
        }
        return false;
    }

    private static boolean isLoop(Tree tree) {
        return (tree instanceof ForLoopTree) ||
            (tree instanceof EnhancedForLoopTree) ||
            (tree instanceof WhileLoopTree) ||
            (tree instanceof DoWhileLoopTree);
    }

    /**
     * Works out the parameters, the value returned, whether the method is static, what it throws and its type
     * parameters.
     */
    private Plan variables(Plan plan) {
        var batch = plan.batch();
        var context = batch.context;
        var unit = plan.unit();
        var start = plan.start();
        var end = plan.end();
        var methodTree = plan.method().getLeaf();
        var methodEnd = (int) context.positions.getEndPosition(methodTree);
        var paths = Inline.pathsOfNames(batch, unit);
        var parameters = new LinkedHashMap<Element, Variable>();
        var assignedInside = new LinkedHashMap<Element, Variable>();
        var declaredInside = new LinkedHashMap<Element, Variable>();
        var usedAfter = new HashSet<Element>();
        for (var use : context.names(unit)) {
            var element = use.element();
            if (!Extract.isLocal(element)) {
                continue;
            }
            var declaration = context.trees.getPath(element);
            if ((declaration == null) || !within(declaration, methodTree)) {
                continue;
            }
            var declaredAt = (int) context.positions.getStartPosition(declaration.getLeaf());
            var inside = (use.start() >= start) && (use.end() <= end);
            var variable = new Variable(element, element.getSimpleName().toString());
            if (inside) {
                var declaredInSelection = (declaredAt >= start) && (declaredAt < end);
                if (declaredInSelection) {
                    declaredInside.putIfAbsent(element, variable);
                    continue;
                }
                var path = paths.get(use.start());
                var assigned = (path != null) && isAssigned(path);
                if (assigned) {
                    assignedInside.putIfAbsent(element, variable);
                }
                if ((path == null) || !isPlainAssignment(path)) {
                    parameters.putIfAbsent(element, variable);
                }
            } else if ((use.start() >= end) && (use.end() <= methodEnd) && !use.declaring()) {
                usedAfter.add(element);
            }
        }
        var outputs = new ArrayList<Variable>();
        var outputInside = false;
        for (var variable : declaredInside.values()) {
            if (usedAfter.contains(variable.element())) {
                outputs.add(variable);
                outputInside = true;
            }
        }
        for (var variable : assignedInside.values()) {
            if (usedAfter.contains(variable.element())) {
                outputs.add(variable);
            }
        }
        if (outputs.size() > 1) {
            var named = String.join(", ", outputs.stream().map(Variable::name).toList());
            var given = "the code gives the code after it more than one value (" + named + ")";
            throw new IllegalArgumentException(given + ": a method returns one");
        }
        if ((plan.expression() != null) && !assignedInside.isEmpty()) {
            throw new IllegalArgumentException("the expression assigns " + assignedInside.values().iterator().next().name());
        }
        var output = outputs.isEmpty() ? null : outputs.getFirst();
        var passedIn = false;
        if ((output != null) && !outputInside) {
            var declaration = context.trees.getPath(output.element());
            var initialized = (output.element().getKind() == ElementKind.PARAMETER) ||
                ((declaration.getLeaf() instanceof VariableTree variable) && (variable.getInitializer() != null));
            if (initialized) {
                parameters.putIfAbsent(output.element(), output);
                passedIn = true;
            } else {
                parameters.remove(output.element());
            }
        }
        var isStatic = Extract.inStaticContext(batch, plan.method());
        var typeParameters = typeParameters(plan, parameters.values(), output);
        return new Plan(
            batch,
            unit,
            plan.statements(),
            plan.expression(),
            plan.method(),
            plan.type(),
            List.copyOf(parameters.values()),
            output,
            outputInside,
            passedIn,
            isStatic,
            thrown(plan),
            plan.expressionType(),
            typeParameters
        );
    }

    private static boolean within(TreePath path, Tree ancestor) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() == ancestor) {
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

    /**
     * Whether a use only assigns the variable ({@code x = …}), not reading it first.
     */
    private static boolean isPlainAssignment(TreePath use) {
        var parent = use.getParentPath().getLeaf();
        return (parent instanceof AssignmentTree assignment) && (assignment.getVariable() == use.getLeaf());
    }

    /**
     * The enclosing method's type parameters, as written, when the new method's types or code use one; else nothing.
     */
    private static String typeParameters(Plan plan, Collection<Variable> parameters, Variable output) {
        if (!(plan.method().getLeaf() instanceof MethodTree method) || method.getTypeParameters().isEmpty()) {
            return "";
        }
        var source = plan.source();
        var context = plan.batch().context;
        var code = source.substring(plan.start(), plan.end());
        var types = new StringBuilder(code);
        for (var parameter : parameters) {
            types.append(' ').append(parameter.element().asType());
        }
        if (output != null) {
            types.append(' ').append(output.element().asType());
        }
        if (plan.expressionType() != null) {
            types.append(' ').append(plan.expressionType());
        }
        var used = false;
        for (var parameter : method.getTypeParameters()) {
            if (JavaAnalyzer.wordIndex(types, parameter.getName().toString(), 0, types.length()) >= 0) {
                used = true;
            }
        }
        if (!used) {
            return "";
        }
        var first = (int) context.positions.getStartPosition(method.getTypeParameters().getFirst());
        var last = (int) context.positions.getEndPosition(method.getTypeParameters().getLast());
        return "<" + source.substring(first, last) + ">";
    }

    /**
     * The checked exceptions the code throws and does not catch itself.
     */
    private static List<TypeMirror> thrown(Plan plan) {
        var context = plan.batch().context;
        var types = context.types;
        var runtime = context.elements.getTypeElement("java.lang.RuntimeException").asType();
        var error = context.elements.getTypeElement("java.lang.Error").asType();
        var found = new ArrayList<TypeMirror>();
        var roots = (plan.expression() != null) ? List.of(plan.expression()) : plan.statements();
        for (var root : roots) {
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                    if (context.trees.getElement(getCurrentPath()) instanceof ExecutableElement method) {
                        for (var type : method.getThrownTypes()) {
                            add(type, getCurrentPath());
                        }
                    }
                    return super.visitMethodInvocation(call, unused);
                }

                @Override
                public Void visitNewClass(NewClassTree created, Void unused) {
                    if (context.trees.getElement(getCurrentPath()) instanceof ExecutableElement constructor) {
                        for (var type : constructor.getThrownTypes()) {
                            add(type, getCurrentPath());
                        }
                    }
                    return super.visitNewClass(created, unused);
                }

                @Override
                public Void visitThrow(ThrowTree thrown, Void unused) {
                    var type = context.trees.getTypeMirror(new TreePath(getCurrentPath(), thrown.getExpression()));
                    if (type != null) {
                        add(type, getCurrentPath());
                    }
                    return super.visitThrow(thrown, unused);
                }

                @Override
                public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                    return null;
                }

                @Override
                public Void visitClass(ClassTree type, Void unused) {
                    return null;
                }

                private void add(TypeMirror type, TreePath at) {
                    if ((type.getKind() != TypeKind.DECLARED) || types.isSubtype(type, runtime) || types.isSubtype(type, error)) {
                        return;
                    }
                    if (caughtInside(at, type, root.getLeaf())) {
                        return;
                    }
                    for (var known : found) {
                        if (types.isSubtype(type, known)) {
                            return;
                        }
                    }
                    found.removeIf(known -> types.isSubtype(known, type));
                    found.add(type);
                }

                private boolean caughtInside(TreePath at, TypeMirror type, Tree top) {
                    for (var path = at; (path != null) && (path.getParentPath() != null); path = path.getParentPath()) {
                        if ((path.getParentPath().getLeaf() instanceof TryTree attempt) && (attempt.getBlock() == path.getLeaf())) {
                            for (var caught : attempt.getCatches()) {
                                if (catches(caught, type)) {
                                    return true;
                                }
                            }
                        }
                        if (path.getLeaf() == top) {
                            return false;
                        }
                    }
                    return false;
                }

                private boolean catches(CatchTree caught, TypeMirror type) {
                    var parameterType = caught.getParameter().getType();
                    var alternatives = (parameterType instanceof UnionTypeTree union)
                        ? union.getTypeAlternatives()
                        : List.of(parameterType);
                    for (var alternative : alternatives) {
                        var caughtType = context.trees.getTypeMirror(context.trees.getPath(plan.unit(), alternative));
                        if ((caughtType != null) && types.isSubtype(type, caughtType)) {
                            return true;
                        }
                    }
                    return false;
                }
            }.scan(root, null);
        }
        return found;
    }
}
