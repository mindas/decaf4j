package decaf4j.analysis;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.PackageTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.util.TreeScanner;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.analysis.FileAnalysis.Edit;
import decaf4j.analysis.FileAnalysis.Fix;
import decaf4j.analysis.FileAnalysis.Problem;
import decaf4j.models.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;

/**
 * decaf4j's own inspections of a Java file that javac has analysed: walks its syntax tree, with the types and elements
 * javac worked out, and reports what each inspection turned on finds, with the fixes for it. A fix rewrites only the
 * text it is about, keeping the rest as it is, so that comments and layout around it stay.
 */
final class Inspector extends TreePathScanner<Void, Void> {

    private static final Set<String> BOXES = Set.of(
        "java.lang.Integer",
        "java.lang.Long",
        "java.lang.Short",
        "java.lang.Byte",
        "java.lang.Character",
        "java.lang.Double",
        "java.lang.Float",
        "java.lang.Boolean"
    );

    /**
     * The members serialization finds by name, which nothing in the code calls or reads.
     */
    private static final Set<String> SERIALIZATION = Set.of(
        "serialVersionUID",
        "serialPersistentFields",
        "writeObject",
        "readObject",
        "readObjectNoData",
        "writeReplace",
        "readResolve"
    );

    private static final Pattern JAVADOC_REFERENCE = Pattern.compile("(?:@link|@linkplain|@see|@throws|@exception|@value)\\s+([\\w.]+)");

    final JavacTask task;
    final JavaAnalyzer.Context context;
    final CompilationUnitTree unit;
    final JavaAnalyzer.Lines lines;
    final String text;
    final int release;
    private final Set<Inspection> enabled;
    private final List<Problem> found = new ArrayList<>();

    /**
     * The local variables declared, in order, for the unused ones.
     */
    final Map<Element, VariableTree> locals = new LinkedHashMap<>();

    /**
     * Where each local variable declaration starts: two that start at the same place are one declaration of several
     * variables, as {@code int a, b;}, which a fix leaves alone.
     */
    private final Map<Long, Integer> declarationStarts = new HashMap<>();

    /**
     * What each local variable's declaration is in: a block, a loop.
     */
    private final Map<Element, Tree> parents = new HashMap<>();

    final Set<Element> named = new HashSet<>();

    /**
     * The casts in the file, by where they start, to fix javac's redundant casts.
     */
    private final Map<Long, TypeCastTree> casts = new HashMap<>();

    /**
     * The boxes made with {@code new} ({@code new Integer(5)}), to fix javac's warning that their constructors are
     * deprecated.
     */
    private final List<NewClassTree> boxes = new ArrayList<>();

    /**
     * The variables assigned anywhere after their declaration: by {@code =}, a compound assignment, {@code ++} or
     * {@code --}.
     */
    final Set<Element> assigned = new HashSet<>();

    /**
     * The private fields and methods declared, in order, for the unused ones and the fields that can be final.
     */
    private final Map<Element, VariableTree> privateFields = new LinkedHashMap<>();

    private final Map<Element, MethodTree> privateMethods = new LinkedHashMap<>();

    /**
     * The simple names of the classes the file declares, nested ones included, which an import must not take.
     */
    private final Set<String> declaredTypes = new HashSet<>();

    private final BugChecks bugs = new BugChecks(this);
    private final SimplifyChecks simplify = new SimplifyChecks(this);
    private final StyleChecks style = new StyleChecks(this);

    private Inspector(JavacTask task, JavaAnalyzer.Context context, CompilationUnitTree unit, int release, Set<Inspection> enabled) {
        this.task = task;
        this.context = context;
        this.unit = unit;
        this.lines = context.lines(unit);
        this.text = lines.text;
        this.release = release;
        this.enabled = enabled;
    }

    /**
     * Inspects {@code unit}, which {@code task} has analysed, for code written for {@code release}; {@code javacWarnings}
     * are the warnings javac gave, which get their inspection and their fixes here.
     */
    static List<Problem> inspect(JavacTask task,
                                 JavaAnalyzer.Context context,
                                 CompilationUnitTree unit,
                                 int release,
                                 Set<Inspection> enabled,
                                 List<Problem> javacWarnings) {
        var inspector = new Inspector(task, context, unit, release, enabled);
        inspector.scan(unit, null);
        inspector.reportUnusedLocals();
        inspector.reportUnusedImports();
        inspector.reportPrivateMembers();
        inspector.style.reportStringBuffers();
        inspector.bugs.checkBidiCharacters();
        var problems = new ArrayList<Problem>();
        for (var warning : javacWarnings) {
            problems.add(inspector.withFixes(warning));
        }
        problems.addAll(inspector.found);
        return problems;
    }

    boolean on(Inspection inspection) {
        return enabled.contains(inspection) && inspection.appliesTo(release);
    }

    /**
     * A javac warning with its fixes: a redundant cast is taken away, and a box made with a deprecated constructor is
     * made with {@code valueOf}.
     */
    private Problem withFixes(Problem warning) {
        if (!warning.fixes().isEmpty()) {
            return warning;
        }
        var at = lines.offset(warning.start());
        var fixes = List.<Fix>of();
        if (warning.inspection() == Inspection.REDUNDANT_CAST) {
            var cast = casts.get((long) at);
            if (cast != null) {
                fixes = List.of(fix("Remove redundant cast", edit(start(cast), end(cast), text(cast.getExpression()))));
            }
        } else if ((warning.inspection() == Inspection.DEPRECATION) || (warning.inspection() == Inspection.REMOVAL)) {
            var box = boxAt(at);
            if (box != null) {
                var type = text(box.getIdentifier());
                var arguments = box.getArguments();
                var values = text.substring(start(arguments.getFirst()), end(arguments.getLast()));
                fixes = List.of(fix("Replace with " + type + ".valueOf()", edit(start(box), end(box), type + ".valueOf(" + values + ")")));
            }
        }
        if (fixes.isEmpty()) {
            return warning;
        }
        return new Problem(warning.start(), warning.end(), false, warning.message(), warning.code(), warning.inspection(), fixes);
    }

    /**
     * The innermost box made with {@code new} that {@code offset} is in, or null.
     */
    private NewClassTree boxAt(int offset) {
        NewClassTree innermost = null;
        for (var box : boxes) {
            if ((start(box) <= offset) && (offset < end(box)) && ((innermost == null) || (start(box) > start(innermost)))) {
                innermost = box;
            }
        }
        return innermost;
    }

    @Override
    public Void visitCompilationUnit(CompilationUnitTree tree, Void unused) {
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree type, Void nothing) {
                declaredTypes.add(type.getSimpleName().toString());
                return super.visitClass(type, nothing);
            }
        }.scan(tree, null);
        return super.visitCompilationUnit(tree, unused);
    }

    /**
     * Imports and the package name are names, not code: they are not looked into.
     */
    @Override
    public Void visitImport(ImportTree tree, Void unused) {
        return null;
    }

    @Override
    public Void visitPackage(PackageTree tree, Void unused) {
        return null;
    }

    @Override
    public Void visitIdentifier(IdentifierTree tree, Void unused) {
        var element = context.trees.getElement(getCurrentPath());
        if (element != null) {
            named.add(element);
            style.checkBufferUse(element);
        }
        return super.visitIdentifier(tree, unused);
    }

    @Override
    public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
        var element = context.trees.getElement(getCurrentPath());
        if (element != null) {
            named.add(element);
            style.checkQualifiedName(tree, element);
        }
        return super.visitMemberSelect(tree, unused);
    }

    @Override
    public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
        var element = context.trees.getElement(getCurrentPath());
        if (element != null) {
            named.add(element);
        }
        return super.visitMemberReference(tree, unused);
    }

    @Override
    public Void visitTypeCast(TypeCastTree tree, Void unused) {
        casts.put(context.positions.getStartPosition(tree), tree);
        return super.visitTypeCast(tree, unused);
    }

    @Override
    public Void visitVariable(VariableTree tree, Void unused) {
        var element = context.trees.getElement(getCurrentPath());
        if ((element != null) && (element.getKind() == ElementKind.LOCAL_VARIABLE) && hasPosition(tree)) {
            locals.put(element, tree);
            parents.put(element, getCurrentPath().getParentPath().getLeaf());
            declarationStarts.merge(context.positions.getStartPosition(tree), 1, Integer::sum);
            if (on(Inspection.LOCAL_VARIABLE_CAN_BE_VAR)) {
                checkVar(tree, element);
            }
            style.checkBufferDeclaration(tree, element);
        } else if ((element != null) && (element.getKind() == ElementKind.FIELD) && hasPosition(tree)) {
            declarationStarts.merge(context.positions.getStartPosition(tree), 1, Integer::sum);
            if (isCheckedPrivate(element) && !isRecordComponent(element) && !isSerialization(element.getSimpleName().toString())) {
                privateFields.put(element, tree);
            }
        }
        return super.visitVariable(tree, unused);
    }

    @Override
    public Void visitBinary(BinaryTree tree, Void unused) {
        var kind = tree.getKind();
        if ((kind == Tree.Kind.EQUAL_TO) || (kind == Tree.Kind.NOT_EQUAL_TO)) {
            checkStringEquality(tree);
            checkBooleanLiteral(tree);
        }
        checkSizeComparedToZero(tree);
        bugs.checkBinary(tree);
        style.checkMixedOperators(tree);
        return super.visitBinary(tree, unused);
    }

    @Override
    public Void visitIf(IfTree tree, Void unused) {
        checkSimplifiableIf(tree);
        checkInstanceofPattern(tree);
        checkBraces(tree.getThenStatement(), "if", start(tree));
        var otherwise = tree.getElseStatement();
        if ((otherwise != null) && !(otherwise instanceof IfTree)) {
            checkBraces(otherwise, "else", text.lastIndexOf("else", start(otherwise)));
        }
        bugs.checkCondition(tree.getCondition());
        simplify.checkCollapsibleIf(tree);
        style.checkRedundantElse(tree);
        return super.visitIf(tree, unused);
    }

    @Override
    public Void visitBlock(BlockTree tree, Void unused) {
        var statements = tree.getStatements();
        for (var i = 0; i + 1 < statements.size(); i++) {
            if (statements.get(i) instanceof IfTree test) {
                checkIfThenReturn(test, statements.get(i + 1));
            }
            simplify.checkReturnedVariable(statements.get(i), statements.get(i + 1));
        }
        return super.visitBlock(tree, unused);
    }

    @Override
    public Void visitForLoop(ForLoopTree tree, Void unused) {
        checkBraces(tree.getStatement(), "for", start(tree));
        if (tree.getCondition() != null) {
            bugs.checkCondition(tree.getCondition());
        }
        simplify.checkRedundantContinue(tree.getStatement());
        style.checkForEach(tree);
        return super.visitForLoop(tree, unused);
    }

    @Override
    public Void visitEnhancedForLoop(EnhancedForLoopTree tree, Void unused) {
        checkBraces(tree.getStatement(), "for", start(tree));
        simplify.checkRedundantContinue(tree.getStatement());
        return super.visitEnhancedForLoop(tree, unused);
    }

    @Override
    public Void visitWhileLoop(WhileLoopTree tree, Void unused) {
        checkBraces(tree.getStatement(), "while", start(tree));
        bugs.checkCondition(tree.getCondition());
        simplify.checkRedundantContinue(tree.getStatement());
        return super.visitWhileLoop(tree, unused);
    }

    @Override
    public Void visitDoWhileLoop(DoWhileLoopTree tree, Void unused) {
        checkBraces(tree.getStatement(), "do", start(tree));
        bugs.checkCondition(tree.getCondition());
        simplify.checkRedundantContinue(tree.getStatement());
        return super.visitDoWhileLoop(tree, unused);
    }

    @Override
    public Void visitConditionalExpression(ConditionalExpressionTree tree, Void unused) {
        if (on(Inspection.NESTED_CONDITIONAL)) {
            for (var branch : List.of(tree.getTrueExpression(), tree.getFalseExpression())) {
                var inner = strip(branch);
                if (inner instanceof ConditionalExpressionTree) {
                    report(Inspection.NESTED_CONDITIONAL, start(inner), end(inner), "Nested conditional expression", List.of());
                }
            }
        }
        bugs.checkCondition(tree.getCondition());
        simplify.checkConditional(tree);
        return super.visitConditionalExpression(tree, unused);
    }

    @Override
    public Void visitLambdaExpression(LambdaExpressionTree tree, Void unused) {
        if (on(Inspection.LAMBDA_CAN_BE_EXPRESSION) &&
            (tree.getBody() instanceof BlockTree body) &&
            (body.getStatements().size() == 1) &&
            (body.getStatements().getFirst() instanceof ReturnTree returned) &&
            (returned.getExpression() != null)) {
            var before = text.substring(start(body) + 1, start(returned));
            var after = text.substring(end(returned), end(body) - 1);
            if (before.isBlank() && after.isBlank()) {
                var fix = fix("Replace with an expression lambda", edit(start(body), end(body), text(returned.getExpression())));
                var message = "The lambda's body only returns a value: it can be that expression";
                report(Inspection.LAMBDA_CAN_BE_EXPRESSION, start(returned), start(returned) + "return".length(), message, List.of(fix));
            }
        }
        simplify.checkMethodReference(tree);
        return super.visitLambdaExpression(tree, unused);
    }

    @Override
    public Void visitMethod(MethodTree tree, Void unused) {
        if (on(Inspection.MISSING_OVERRIDE)) {
            checkOverride(tree);
        }
        var element = context.trees.getElement(getCurrentPath());
        if ((element != null) &&
            (element.getKind() == ElementKind.METHOD) &&
            isCheckedPrivate(element) &&
            (context.elements.getOrigin(element) == Elements.Origin.EXPLICIT) &&
            !isSerialization(tree.getName().toString()) &&
            hasPosition(tree)) {
            privateMethods.put(element, tree);
        }
        bugs.checkEqualsOverload(tree, element);
        simplify.checkRedundantReturn(tree);
        return super.visitMethod(tree, unused);
    }

    @Override
    public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
        bugs.checkInvocation(tree);
        simplify.checkInvocation(tree);
        return super.visitMethodInvocation(tree, unused);
    }

    @Override
    public Void visitNewClass(NewClassTree tree, Void unused) {
        var type = typeOf(tree);
        if ((type instanceof DeclaredType declared) &&
            BOXES.contains(((TypeElement) declared.asElement()).getQualifiedName().toString()) &&
            !tree.getArguments().isEmpty() &&
            (tree.getClassBody() == null)) {
            boxes.add(tree);
        }
        bugs.checkNewClass(tree);
        simplify.checkNewString(tree);
        return super.visitNewClass(tree, unused);
    }

    @Override
    public Void visitExpressionStatement(ExpressionStatementTree tree, Void unused) {
        bugs.checkStatement(tree);
        return super.visitExpressionStatement(tree, unused);
    }

    @Override
    public Void visitAssignment(AssignmentTree tree, Void unused) {
        noteAssigned(tree.getVariable());
        bugs.checkSelfAssignment(tree);
        style.checkConcatenationInLoop(tree, tree.getVariable(), tree.getExpression());
        return super.visitAssignment(tree, unused);
    }

    @Override
    public Void visitCompoundAssignment(CompoundAssignmentTree tree, Void unused) {
        noteAssigned(tree.getVariable());
        if (tree.getKind() == Tree.Kind.PLUS_ASSIGNMENT) {
            style.checkConcatenationInLoop(tree, tree.getVariable(), null);
        }
        return super.visitCompoundAssignment(tree, unused);
    }

    @Override
    public Void visitUnary(UnaryTree tree, Void unused) {
        switch (tree.getKind()) {
            case PREFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_INCREMENT, POSTFIX_DECREMENT -> noteAssigned(tree.getExpression());
            default -> {
            }
        }
        return super.visitUnary(tree, unused);
    }

    @Override
    public Void visitCatch(CatchTree tree, Void unused) {
        bugs.checkEmptyCatch(tree);
        return super.visitCatch(tree, unused);
    }

    @Override
    public Void visitThrow(ThrowTree tree, Void unused) {
        bugs.checkLostCause(tree);
        return super.visitThrow(tree, unused);
    }

    @Override
    public Void visitLiteral(LiteralTree tree, Void unused) {
        style.checkLongSuffix(tree);
        return super.visitLiteral(tree, unused);
    }

    @Override
    public Void visitSwitch(SwitchTree tree, Void unused) {
        style.checkSwitchArrows(tree);
        return super.visitSwitch(tree, unused);
    }

    private void noteAssigned(ExpressionTree variable) {
        var element = elementOf(variable);
        if (element != null) {
            assigned.add(element);
        }
    }

    /**
     * Whether a private member is one the unused and final inspections look at: not one with annotations, which a
     * framework may use, and not one in a class Lombok fills in.
     */
    private boolean isCheckedPrivate(Element element) {
        if (!element.getModifiers().contains(Modifier.PRIVATE) || !element.getAnnotationMirrors().isEmpty()) {
            return false;
        }
        for (var owner = element.getEnclosingElement(); owner instanceof TypeElement type; owner = owner.getEnclosingElement()) {
            for (var annotation : type.getAnnotationMirrors()) {
                if (annotation.getAnnotationType().toString().startsWith("lombok.")) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isRecordComponent(Element field) {
        return (field.getEnclosingElement().getKind() == ElementKind.RECORD) && !field.getModifiers().contains(Modifier.STATIC);
    }

    private static boolean isSerialization(String name) {
        return SERIALIZATION.contains(name);
    }

    private void checkStringEquality(BinaryTree tree) {
        if (!on(Inspection.STRING_EQUALITY)) {
            return;
        }
        var left = tree.getLeftOperand();
        var right = tree.getRightOperand();
        if (!isClass(typeOf(left), "java.lang.String") || !isClass(typeOf(right), "java.lang.String")) {
            return;
        }
        var receiver = left;
        var argument = right;
        if ((strip(right).getKind() == Tree.Kind.STRING_LITERAL) && (strip(left).getKind() != Tree.Kind.STRING_LITERAL)) {
            receiver = right;
            argument = left;
        }
        var call = receiver(receiver) + ".equals(" + text(argument) + ")";
        var negated = tree.getKind() == Tree.Kind.NOT_EQUAL_TO;
        var operator = negated ? "!=" : "==";
        var fix = fix("Replace " + operator + " with equals()", edit(start(tree), end(tree), negated ? "!" + call : call));
        var message = "Strings compared with " + operator + ", which compares whether they are the same object: use equals()";
        report(Inspection.STRING_EQUALITY, start(tree), end(tree), message, List.of(fix));
    }

    private void checkBooleanLiteral(BinaryTree tree) {
        if (!on(Inspection.BOOLEAN_LITERAL_COMPARISON)) {
            return;
        }
        LiteralTree literal;
        ExpressionTree other;
        if (strip(tree.getRightOperand()) instanceof LiteralTree right && (right.getKind() == Tree.Kind.BOOLEAN_LITERAL)) {
            literal = right;
            other = tree.getLeftOperand();
        } else if (strip(tree.getLeftOperand()) instanceof LiteralTree left && (left.getKind() == Tree.Kind.BOOLEAN_LITERAL)) {
            literal = left;
            other = tree.getRightOperand();
        } else {
            return;
        }
        var type = typeOf(other);
        if ((type == null) || (type.getKind() != TypeKind.BOOLEAN)) {
            return;
        }
        var keeps = (tree.getKind() == Tree.Kind.EQUAL_TO) == Boolean.TRUE.equals(literal.getValue());
        var simpler = keeps ? text(other) : negate(other);
        var fix = fix("Simplify to " + shortened(simpler), edit(start(tree), end(tree), simpler));
        var message = "Comparison with " + literal.getValue() + " can be simplified";
        report(Inspection.BOOLEAN_LITERAL_COMPARISON, start(tree), end(tree), message, List.of(fix));
    }

    private void checkSizeComparedToZero(BinaryTree tree) {
        if (!on(Inspection.SIZE_COMPARED_TO_ZERO)) {
            return;
        }
        var left = strip(tree.getLeftOperand());
        var right = strip(tree.getRightOperand());
        MethodInvocationTree call;
        Boolean empty;
        if (isZero(right) && (left instanceof MethodInvocationTree invocation)) {
            call = invocation;
            empty = switch (tree.getKind()) {
                case EQUAL_TO, LESS_THAN_EQUAL -> true;
                case NOT_EQUAL_TO, GREATER_THAN -> false;
                default -> null;
            };
        } else if (isZero(left) && (right instanceof MethodInvocationTree invocation)) {
            call = invocation;
            empty = switch (tree.getKind()) {
                case EQUAL_TO, GREATER_THAN_EQUAL -> true;
                case NOT_EQUAL_TO, LESS_THAN -> false;
                default -> null;
            };
        } else {
            return;
        }
        if ((empty == null) || !call.getArguments().isEmpty() || !(call.getMethodSelect() instanceof MemberSelectTree select)) {
            return;
        }
        var name = select.getIdentifier().toString();
        var receiverType = typeOf(select.getExpression());
        var sized = name.equals("size") && (isSubtype(receiverType, "java.util.Collection") || isSubtype(receiverType, "java.util.Map"));
        var lengthy = name.equals("length") && isClass(receiverType, "java.lang.String");
        if (!sized && !lengthy) {
            return;
        }
        var isEmpty = receiver(select.getExpression()) + ".isEmpty()";
        var replacement = empty ? isEmpty : "!" + isEmpty;
        var fix = fix("Replace with " + shortened(replacement), edit(start(tree), end(tree), replacement));
        var message = name + "() compared with 0: isEmpty() says it plainly";
        report(Inspection.SIZE_COMPARED_TO_ZERO, start(tree), end(tree), message, List.of(fix));
    }

    static boolean isZero(ExpressionTree tree) {
        return (tree instanceof LiteralTree literal) &&
            (literal.getKind() == Tree.Kind.INT_LITERAL) &&
            Integer.valueOf(0).equals(literal.getValue());
    }

    /**
     * {@code if (c) return true; else return false;}, braces or not, becomes {@code return c;}.
     */
    private void checkSimplifiableIf(IfTree tree) {
        if (!on(Inspection.SIMPLIFIABLE_IF) || (tree.getElseStatement() == null)) {
            return;
        }
        var whenTrue = returnedLiteral(single(tree.getThenStatement()));
        var whenFalse = returnedLiteral(single(tree.getElseStatement()));
        if ((whenTrue != null) && (whenFalse != null) && (whenTrue.booleanValue() != whenFalse.booleanValue())) {
            reportSimplifiableIf(tree, end(tree), whenTrue);
        }
    }

    /**
     * {@code if (c) return true; return false;} becomes {@code return c;}.
     */
    private void checkIfThenReturn(IfTree tree, StatementTree next) {
        if (!on(Inspection.SIMPLIFIABLE_IF) || (tree.getElseStatement() != null)) {
            return;
        }
        var whenTrue = returnedLiteral(single(tree.getThenStatement()));
        var otherwise = returnedLiteral(next);
        if ((whenTrue != null) && (otherwise != null) && (whenTrue.booleanValue() != otherwise.booleanValue())) {
            if (text.substring(end(tree), start(next)).isBlank()) {
                reportSimplifiableIf(tree, end(next), whenTrue);
            }
        }
    }

    private void reportSimplifiableIf(IfTree tree, int end, boolean whenTrue) {
        var condition = strip(tree.getCondition());
        var returned = "return " + (whenTrue ? text(condition) : negate(condition)) + ";";
        var fix = fix("Replace with " + shortened(returned), edit(start(tree), end, returned));
        report(Inspection.SIMPLIFIABLE_IF, start(tree), start(tree) + 2, "The if statement can be a single return", List.of(fix));
    }

    /**
     * The statement a block holds when it holds just one, the statement itself when it is not a block, or null.
     */
    static StatementTree single(StatementTree statement) {
        if (statement instanceof BlockTree block) {
            return (block.getStatements().size() == 1) ? block.getStatements().getFirst() : null;
        }
        return statement;
    }

    private static Boolean returnedLiteral(StatementTree statement) {
        if ((statement instanceof ReturnTree returned) &&
            (returned.getExpression() != null) &&
            (strip(returned.getExpression()) instanceof LiteralTree literal) &&
            (literal.getKind() == Tree.Kind.BOOLEAN_LITERAL)) {
            return (Boolean) literal.getValue();
        }
        return null;
    }

    /**
     * {@code if (o instanceof Shop) { Shop shop = (Shop) o; ...} } becomes {@code if (o instanceof Shop shop) { ...} }.
     */
    private void checkInstanceofPattern(IfTree tree) {
        if (!on(Inspection.INSTANCEOF_PATTERN) ||
            !(strip(tree.getCondition()) instanceof InstanceOfTree test) ||
            (test.getPattern() != null) ||
            !(strip(test.getExpression()) instanceof IdentifierTree subject) ||
            !(tree.getThenStatement() instanceof BlockTree block) ||
            block.getStatements().isEmpty() ||
            !(block.getStatements().getFirst() instanceof VariableTree variable) ||
            (variable.getInitializer() == null) ||
            !(strip(variable.getInitializer()) instanceof TypeCastTree cast) ||
            !(strip(cast.getExpression()) instanceof IdentifierTree castSubject)) {
            return;
        }
        var typeText = text(test.getType());
        if (!castSubject.getName().contentEquals(subject.getName()) || !text(cast.getType()).equals(typeText)) {
            return;
        }
        var declared = variable.getType();
        if (hasPosition(declared) && !text(declared).equals("var") && !text(declared).equals(typeText)) {
            return;
        }
        var modifiers = variable.getModifiers().getFlags().contains(Modifier.FINAL) ? "final " : "";
        var name = variable.getName().toString();
        var fix = fix(
            "Replace with pattern variable '" + name + "'",
            edit(start(test.getType()), end(test.getType()), modifiers + typeText + " " + name),
            deletion(start(variable), end(variable))
        );
        var message = "instanceof followed by a cast: " + name + " can be a pattern variable";
        report(Inspection.INSTANCEOF_PATTERN, start(test), end(test), message, List.of(fix));
    }

    /**
     * A statement's body that is a single statement rather than a block: {@code keywordAt} is where the statement's
     * keyword ({@code if}, {@code else}, {@code for}) is, and its line's indent is the braces'.
     */
    private void checkBraces(StatementTree body, String keyword, int keywordAt) {
        if (!on(Inspection.MISSING_BRACES) ||
            (body == null) ||
            (body instanceof BlockTree) ||
            (body.getKind() == Tree.Kind.EMPTY_STATEMENT) ||
            (keywordAt < 0) ||
            !hasPosition(body)) {
            return;
        }
        var from = start(body);
        while ((from > 0) && Character.isWhitespace(text.charAt(from - 1))) {
            from--;
        }
        var indent = indentAt(keywordAt);
        var inner = indent + (indent.contains("\t") ? "\t" : "    ");
        var braced = " {\n" + inner + text(body) + "\n" + indent + "}";
        var fix = fix("Add braces", edit(from, end(body), braced));
        var message = "'" + keyword + "' without braces";
        report(Inspection.MISSING_BRACES, keywordAt, keywordAt + keyword.length(), message, List.of(fix));
    }

    private void checkOverride(MethodTree tree) {
        if (!(context.trees.getElement(getCurrentPath()) instanceof ExecutableElement method) ||
            (method.getKind() != ElementKind.METHOD) ||
            method.getModifiers().contains(Modifier.STATIC) ||
            method.getModifiers().contains(Modifier.PRIVATE) ||
            (context.elements.getOrigin(method) != Elements.Origin.EXPLICIT) ||
            (tree.getReturnType() == null) ||
            !hasPosition(tree) ||
            !hasPosition(tree.getReturnType())) {
            return;
        }
        for (var annotation : method.getAnnotationMirrors()) {
            var type = (TypeElement) annotation.getAnnotationType().asElement();
            if (type.getQualifiedName().contentEquals("java.lang.Override")) {
                return;
            }
        }
        if (!(method.getEnclosingElement() instanceof TypeElement owner) || !overridesAny(method, owner)) {
            return;
        }
        var name = tree.getName().toString();
        var nameAt = wordAt(name, end(tree.getReturnType()));
        if (nameAt < 0) {
            return;
        }
        var start = start(tree);
        var fix = fix("Add @Override", edit(start, start, "@Override\n" + indentAt(start)));
        var message = name + "() overrides a supertype's method but is not marked @Override";
        report(Inspection.MISSING_OVERRIDE, nameAt, nameAt + name.length(), message, List.of(fix));
    }

    private boolean overridesAny(ExecutableElement method, TypeElement owner) {
        var seen = new HashSet<Element>();
        var waiting = new ArrayDeque<TypeMirror>(context.types.directSupertypes(owner.asType()));
        while (!waiting.isEmpty()) {
            var type = waiting.removeFirst();
            if (!(context.types.asElement(type) instanceof TypeElement superType) || !seen.add(superType)) {
                continue;
            }
            for (var candidate : ElementFilter.methodsIn(superType.getEnclosedElements())) {
                if (candidate.getSimpleName().equals(method.getSimpleName()) && context.elements.overrides(method, candidate, owner)) {
                    return true;
                }
            }
            waiting.addAll(context.types.directSupertypes(type));
        }
        return false;
    }

    /**
     * A local variable whose declared type is its initializer's (or its loop's elements') can be {@code var}, unless the
     * initializer takes its type from the declaration, as a lambda, a diamond or a generic method's call does.
     */
    private void checkVar(VariableTree tree, Element element) {
        var declared = tree.getType();
        if (!hasPosition(declared) || text(declared).equals("var") || !singleDeclaration(tree)) {
            return;
        }
        var parent = getCurrentPath().getParentPath().getLeaf();
        TypeMirror actual;
        if ((parent instanceof EnhancedForLoopTree loop) && (loop.getVariable() == tree)) {
            actual = elementType(context.trees.getTypeMirror(new TreePath(getCurrentPath().getParentPath(), loop.getExpression())));
        } else if ((tree.getInitializer() != null) && (parent instanceof BlockTree || parent instanceof ForLoopTree)) {
            var initializer = strip(tree.getInitializer());
            if (takesTargetType(initializer)) {
                return;
            }
            actual = typeOf(tree.getInitializer());
        } else {
            return;
        }
        if ((actual == null) || (actual.getKind() == TypeKind.ERROR) || !context.types.isSameType(element.asType(), actual)) {
            return;
        }
        var name = tree.getName().toString();
        var fix = fix("Replace the type with var", edit(start(declared), end(declared), "var"));
        report(Inspection.LOCAL_VARIABLE_CAN_BE_VAR, start(declared), end(declared), "The type of " + name + " can be var", List.of(fix));
    }

    boolean takesTargetType(ExpressionTree initializer) {
        return switch (initializer) {
            case LiteralTree literal -> literal.getKind() == Tree.Kind.NULL_LITERAL;
            case LambdaExpressionTree _ -> true;
            case NewArrayTree array -> array.getType() == null;
            case NewClassTree created -> isDiamond(created);
            case MethodInvocationTree call -> call.getTypeArguments().isEmpty() && isGeneric(call);
            default -> switch (initializer.getKind()) {
                case MEMBER_REFERENCE, CONDITIONAL_EXPRESSION, SWITCH_EXPRESSION -> true;
                default -> false;
            };
        };
    }

    private static boolean isDiamond(NewClassTree created) {
        return (created.getIdentifier() instanceof ParameterizedTypeTree generic) && generic.getTypeArguments().isEmpty();
    }

    private boolean isGeneric(MethodInvocationTree call) {
        var path = TreePath.getPath(getCurrentPath(), call);
        return (path == null) ||
            !(context.trees.getElement(path) instanceof ExecutableElement method) ||
            !method.getTypeParameters().isEmpty();
    }

    /**
     * The type of an array's or an {@code Iterable}'s elements, or null when it has none that can be named.
     */
    private TypeMirror elementType(TypeMirror type) {
        if (type instanceof ArrayType array) {
            return array.getComponentType();
        }
        var seen = new HashSet<Element>();
        var waiting = new ArrayDeque<TypeMirror>();
        if (type != null) {
            waiting.add(type);
        }
        while (!waiting.isEmpty()) {
            var next = waiting.removeFirst();
            if ((next instanceof DeclaredType declared) && (declared.asElement() instanceof TypeElement element) && seen.add(element)) {
                if (element.getQualifiedName().contentEquals("java.lang.Iterable")) {
                    var arguments = declared.getTypeArguments();
                    return ((arguments.size() == 1) && (arguments.getFirst().getKind() == TypeKind.DECLARED)) ? arguments.getFirst() : null;
                }
                waiting.addAll(context.types.directSupertypes(next));
            }
        }
        return null;
    }

    private void reportUnusedLocals() {
        if (!on(Inspection.UNUSED_VARIABLE)) {
            return;
        }
        for (var entry : locals.entrySet()) {
            var tree = entry.getValue();
            var name = tree.getName().toString();
            if (named.contains(entry.getKey()) || name.equals("_") || name.isEmpty()) {
                continue;
            }
            var from = hasPosition(tree.getType()) ? end(tree.getType()) : start(tree);
            var nameAt = wordAt(name, from);
            if (nameAt < 0) {
                continue;
            }
            var parent = parents.get(entry.getKey());
            var fixes = new ArrayList<Fix>();
            var inLoop = (parent instanceof EnhancedForLoopTree loop) && (loop.getVariable() == tree);
            if ((release >= 22) && ((tree.getInitializer() != null) || inLoop)) {
                fixes.add(fix("Rename " + name + " to _", edit(nameAt, nameAt + name.length(), "_")));
            }
            var pure = (tree.getInitializer() == null) || sideEffectFree(strip(tree.getInitializer()));
            if ((parent instanceof BlockTree) && pure && singleDeclaration(tree)) {
                fixes.add(fix("Remove variable " + name, deletion(start(tree), end(tree))));
            }
            report(Inspection.UNUSED_VARIABLE, nameAt, nameAt + name.length(), "Variable " + name + " is never used", fixes);
        }
    }

    /**
     * Private fields and methods nothing in the file refers to, and private fields given their value where they are
     * declared and never assigned again, which can be final.
     */
    private void reportPrivateMembers() {
        for (var entry : privateFields.entrySet()) {
            var tree = entry.getValue();
            var name = tree.getName().toString();
            var nameAt = wordAt(name, hasPosition(tree.getType()) ? end(tree.getType()) : start(tree));
            if (nameAt < 0) {
                continue;
            }
            if (!named.contains(entry.getKey())) {
                if (on(Inspection.UNUSED_PRIVATE_FIELD)) {
                    var fixes = new ArrayList<Fix>();
                    var pure = (tree.getInitializer() == null) || sideEffectFree(strip(tree.getInitializer()));
                    if (pure && singleDeclaration(tree)) {
                        fixes.add(fix("Remove field " + name, memberDeletion(tree)));
                    }
                    var message = "Private field " + name + " is never used";
                    report(Inspection.UNUSED_PRIVATE_FIELD, nameAt, nameAt + name.length(), message, fixes);
                }
                continue;
            }
            var modifiers = entry.getKey().getModifiers();
            if (on(Inspection.FIELD_CAN_BE_FINAL) &&
                (tree.getInitializer() != null) &&
                !modifiers.contains(Modifier.FINAL) &&
                !modifiers.contains(Modifier.VOLATILE) &&
                !assigned.contains(entry.getKey()) &&
                hasPosition(tree.getType()) &&
                singleDeclaration(tree)) {
                var fix = fix("Make " + name + " final", edit(start(tree.getType()), start(tree.getType()), "final "));
                var message = "Private field " + name + " is never assigned again: it can be final";
                report(Inspection.FIELD_CAN_BE_FINAL, nameAt, nameAt + name.length(), message, List.of(fix));
            }
        }
        if (!on(Inspection.UNUSED_PRIVATE_METHOD)) {
            return;
        }
        for (var entry : privateMethods.entrySet()) {
            var tree = entry.getValue();
            var name = tree.getName().toString();
            var nameAt = wordAt(name, hasPosition(tree.getReturnType()) ? end(tree.getReturnType()) : start(tree));
            if (named.contains(entry.getKey()) || (nameAt < 0)) {
                continue;
            }
            var fix = fix("Remove method " + name + "()", memberDeletion(tree));
            var message = "Private method " + name + "() is never used";
            report(Inspection.UNUSED_PRIVATE_METHOD, nameAt, nameAt + name.length(), message, List.of(fix));
        }
    }

    /**
     * Takes a field or method away with its Javadoc comment, and a blank line it leaves doubled.
     */
    Edit memberDeletion(Tree tree) {
        var start = start(tree);
        var before = start;
        while ((before > 0) && Character.isWhitespace(text.charAt(before - 1))) {
            before--;
        }
        if ((before >= 2) && text.startsWith("*/", before - 2)) {
            var open = text.lastIndexOf("/**", before - 2);
            if ((open >= 0) && (text.indexOf("*/", open) == before - 2)) {
                start = open;
            }
        }
        var end = end(tree);
        var lineStart = text.lastIndexOf('\n', start - 1) + 1;
        var lineEnd = text.indexOf('\n', end);
        if ((lineEnd < 0) || !text.substring(lineStart, start).isBlank() || !text.substring(end, lineEnd).isBlank()) {
            return deletion(start, end);
        }
        var after = lineEnd + 1;
        var nextEnd = text.indexOf('\n', after);
        var previous = (lineStart == 0) ? "" : text.substring(text.lastIndexOf('\n', lineStart - 2) + 1, lineStart).strip();
        if ((previous.isEmpty() || previous.endsWith("{")) && (nextEnd >= 0) && text.substring(after, nextEnd).isBlank()) {
            after = nextEnd + 1;
        }
        return edit(lineStart, after, "");
    }

    /**
     * What {@code tree}, under the node being visited, refers to, or null.
     */
    Element elementOf(Tree tree) {
        var path = TreePath.getPath(getCurrentPath(), tree);
        return (path == null) ? null : context.trees.getElement(path);
    }

    /**
     * The class the node being visited is in, or null.
     */
    TypeElement enclosingClass() {
        for (var path = getCurrentPath(); path != null; path = path.getParentPath()) {
            if (path.getLeaf() instanceof ClassTree) {
                return (context.trees.getElement(path) instanceof TypeElement type) ? type : null;
            }
        }
        return null;
    }

    /**
     * The name to write {@code type} by in the file: its simple name, with an import of it added to {@code edits} when
     * the file needs one; or null when the simple name would mean another class there.
     */
    String nameFor(TypeElement type, List<Edit> edits) {
        var qualified = type.getQualifiedName().toString();
        var simple = type.getSimpleName().toString();
        var container = qualified.substring(0, Math.max(0, qualified.length() - simple.length() - 1));
        var imported = false;
        for (var tree : unit.getImports()) {
            var name = tree.getQualifiedIdentifier().toString();
            if (tree.isStatic()) {
                continue;
            }
            if (name.equals(qualified) || name.equals(container + ".*")) {
                imported = true;
            } else if (simpleName(name).equals(simple)) {
                return null;
            }
        }
        var own = (unit.getPackageName() == null) ? "" : unit.getPackageName().toString();
        var local = own.isEmpty() ? simple : own + "." + simple;
        if (declaredTypes.contains(simple)) {
            return isEnclosingOrOwn(type) ? simple : null;
        }
        if (imported || container.equals(own)) {
            return simple;
        }
        if (container.equals("java.lang")) {
            return (context.elements.getTypeElement(local) == null) ? simple : null;
        }
        if ((context.elements.getTypeElement(local) != null) || (context.elements.getTypeElement("java.lang." + simple) != null)) {
            return null;
        }
        var spot = Completions.ImportSpot.in(text.lines().toList());
        var insert = edit(lines.offset(new Pos(spot.line(), 0)), lines.offset(new Pos(spot.line(), 0)), spot.text(qualified));
        if (!edits.contains(insert)) {
            edits.add(insert);
        }
        return simple;
    }

    /**
     * Whether {@code type} is declared in this file.
     */
    private boolean isEnclosingOrOwn(TypeElement type) {
        var path = context.trees.getPath(type);
        return (path != null) && (path.getCompilationUnit() == unit);
    }

    /**
     * {@code code}, whose first line is where it starts, with {@code unit} taken off the start of each line after it.
     */
    static String dedent(String code, String unit) {
        if (unit.isEmpty()) {
            return code;
        }
        var result = new StringBuilder();
        var first = true;
        for (var line : code.split("\n", -1)) {
            if (!first) {
                result.append('\n');
            }
            result.append(!first && line.startsWith(unit) ? line.substring(unit.length()) : line);
            first = false;
        }
        return result.toString();
    }

    /**
     * Whether evaluating {@code tree} changes nothing, so that it may be left out or evaluated another number of times:
     * names, literals, operators on them, and calls to methods whose names say they only look ({@code isEmpty()},
     * {@code getName()}).
     */
    static boolean pure(ExpressionTree tree) {
        return switch (tree) {
            case LiteralTree _, IdentifierTree _ -> true;
            case ParenthesizedTree parenthesized -> pure(parenthesized.getExpression());
            case MemberSelectTree select -> pure(select.getExpression());
            case BinaryTree binary -> pure(binary.getLeftOperand()) && pure(binary.getRightOperand());
            case InstanceOfTree test -> pure(test.getExpression());
            case ConditionalExpressionTree choice ->
                pure(choice.getCondition()) && pure(choice.getTrueExpression()) && pure(choice.getFalseExpression());
            case UnaryTree unary -> switch (unary.getKind()) {
                case PREFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_INCREMENT, POSTFIX_DECREMENT -> false;
                default -> pure(unary.getExpression());
            };
            case MethodInvocationTree call -> looks(call) && call.getArguments().stream().allMatch(Inspector::pure);
            default -> false;
        };
    }

    private static boolean looks(MethodInvocationTree call) {
        var select = call.getMethodSelect();
        var name = switch (select) {
            case MemberSelectTree member -> {
                if (!pure(member.getExpression())) {
                    yield "";
                }
                yield member.getIdentifier().toString();
            }
            case IdentifierTree identifier -> identifier.getName().toString();
            default -> "";
        };
        return name.matches("(is|has|get)([A-Z].*)?|equals|contains|size|length|isEmpty|startsWith|endsWith|charAt|containsKey");
    }

    static boolean sideEffectFree(ExpressionTree tree) {
        return switch (tree) {
            case LiteralTree _, IdentifierTree _, LambdaExpressionTree _ -> true;
            case MemberSelectTree select -> sideEffectFree(strip(select.getExpression()));
            default -> tree.getKind() == Tree.Kind.MEMBER_REFERENCE;
        };
    }

    /**
     * Whether a local variable is declared on its own, ending its statement, rather than with others ({@code int a, b;}).
     */
    boolean singleDeclaration(VariableTree tree) {
        var start = context.positions.getStartPosition(tree);
        var end = end(tree);
        if (declarationStarts.getOrDefault(start, 0) > 1) {
            return false;
        }
        var after = end;
        while ((after < text.length()) && Character.isWhitespace(text.charAt(after))) {
            after++;
        }
        var ends = (end > 0) && (text.charAt(end - 1) == ';');
        var next = (after < text.length()) ? text.charAt(after) : ';';
        return ends || (next == ';') || (next == ':') || (next == ')');
    }

    /**
     * Imports that supply nothing the file uses, as {@link ImportNeeds} tells, nor a name a Javadoc comment refers to,
     * nor perhaps a name javac could not resolve.
     */
    private void reportUnusedImports() {
        if (!on(Inspection.UNUSED_IMPORT)) {
            return;
        }
        var needs = ImportNeeds.of(task, unit);
        var supplied = new HashSet<String>();
        var containers = new HashSet<String>();
        for (var name : needs.types()) {
            supplied.add(name.qualified());
            containers.add(name.container());
        }
        for (var name : needs.statics()) {
            supplied.add(name.qualified());
            containers.add(name.container());
        }
        var mentioned = new HashSet<String>();
        var matcher = JAVADOC_REFERENCE.matcher(text);
        while (matcher.find()) {
            mentioned.add(matcher.group(1).split("[.#]")[0]);
        }
        var unused = new ArrayList<ImportTree>();
        for (var tree : unit.getImports()) {
            if (tree.isModule() || !hasPosition(tree)) {
                continue;
            }
            var name = tree.getQualifiedIdentifier().toString();
            var used = name.endsWith(".*") ?
                containers.contains(name.substring(0, name.length() - 2)) || !needs.unresolved().isEmpty() :
                supplied.contains(name) || needs.unresolved().contains(simpleName(name)) || mentioned.contains(simpleName(name));
            if (!used) {
                unused.add(tree);
            }
        }
        var all = new ArrayList<Edit>();
        for (var tree : unused) {
            all.add(deletion(start(tree), end(tree)));
        }
        for (var tree : unused) {
            var fixes = new ArrayList<Fix>();
            fixes.add(fix("Remove unused import", deletion(start(tree), end(tree))));
            if (unused.size() > 1) {
                fixes.add(new Fix("Remove all unused imports", all));
            }
            var name = tree.getQualifiedIdentifier().toString();
            report(Inspection.UNUSED_IMPORT, start(tree), end(tree), "Unused import " + name, fixes);
        }
    }

    static String simpleName(String qualified) {
        return qualified.substring(qualified.lastIndexOf('.') + 1);
    }

    void report(Inspection inspection, int start, int end, String message, List<Fix> fixes) {
        found.add(new Problem(lines.pos(start), lines.pos(end), false, message, null, inspection, fixes));
    }

    static Fix fix(String title, Edit... edits) {
        return new Fix(title, List.of(edits));
    }

    Edit edit(int start, int end, String replacement) {
        return new Edit(lines.pos(start), lines.pos(end), replacement);
    }

    /**
     * Takes a statement away: its whole line when nothing else is on it, else just the statement.
     */
    Edit deletion(int start, int end) {
        var lineStart = text.lastIndexOf('\n', start - 1) + 1;
        var lineEnd = text.indexOf('\n', end);
        if (lineEnd < 0) {
            lineEnd = text.length();
        }
        if (text.substring(lineStart, start).isBlank() && text.substring(end, lineEnd).isBlank()) {
            return edit(lineStart, Math.min(text.length(), lineEnd + 1), "");
        }
        var after = end;
        while ((after < lineEnd) && (text.charAt(after) == ' ')) {
            after++;
        }
        return edit(start, after, "");
    }

    /**
     * The white space a line starts with, for the line {@code offset} is on.
     */
    String indentAt(int offset) {
        var lineStart = text.lastIndexOf('\n', offset - 1) + 1;
        var at = lineStart;
        while ((at < text.length()) && ((text.charAt(at) == ' ') || (text.charAt(at) == '\t'))) {
            at++;
        }
        return text.substring(lineStart, at);
    }

    /**
     * Where {@code word} next stands as a whole word from {@code from} on, or -1.
     */
    int wordAt(String word, int from) {
        var at = text.indexOf(word, Math.max(0, from));
        while (at >= 0) {
            var before = (at == 0) || !Character.isJavaIdentifierPart(text.charAt(at - 1));
            var afterAt = at + word.length();
            var after = (afterAt >= text.length()) || !Character.isJavaIdentifierPart(text.charAt(afterAt));
            if (before && after) {
                return at;
            }
            at = text.indexOf(word, at + 1);
        }
        return -1;
    }

    /**
     * An expression as the receiver of a method call: in parentheses unless it binds tighter than the call's dot.
     */
    String receiver(ExpressionTree tree) {
        return binds(tree) ? text(tree) : "(" + text(tree) + ")";
    }

    /**
     * The negation of a boolean expression: {@code !c}, {@code !(a && b)}, or {@code c} for {@code !c}.
     */
    String negate(ExpressionTree tree) {
        var inner = strip(tree);
        if ((inner instanceof UnaryTree unary) && (unary.getKind() == Tree.Kind.LOGICAL_COMPLEMENT)) {
            return text(unary.getExpression());
        }
        return "!" + receiver(tree);
    }

    static boolean binds(ExpressionTree tree) {
        return (tree instanceof LiteralTree) ||
            switch (tree.getKind()) {
                case IDENTIFIER, MEMBER_SELECT, METHOD_INVOCATION, ARRAY_ACCESS, PARENTHESIZED, NEW_CLASS -> true;
                default -> false;
            };
    }

    static ExpressionTree strip(ExpressionTree tree) {
        var inner = tree;
        while (inner instanceof ParenthesizedTree parenthesized) {
            inner = parenthesized.getExpression();
        }
        return inner;
    }

    static String shortened(String code) {
        var line = code.replaceAll("\\s+", " ");
        return (line.length() <= 40) ? line : line.substring(0, 39) + "…";
    }

    /**
     * The type of an expression under the node being visited (its child, or deeper).
     */
    TypeMirror typeOf(Tree tree) {
        var path = TreePath.getPath(getCurrentPath(), tree);
        return (path == null) ? null : context.trees.getTypeMirror(path);
    }

    boolean isClass(TypeMirror type, String qualified) {
        return (type instanceof DeclaredType declared) &&
            (declared.asElement() instanceof TypeElement element) &&
            element.getQualifiedName().contentEquals(qualified);
    }

    boolean isSubtype(TypeMirror type, String qualified) {
        var target = context.elements.getTypeElement(qualified);
        return (type instanceof DeclaredType) &&
            (target != null) &&
            context.types.isSubtype(context.types.erasure(type), context.types.erasure(target.asType()));
    }

    boolean hasPosition(Tree tree) {
        return (tree != null) && (start(tree) >= 0) && (end(tree) > start(tree));
    }

    int start(Tree tree) {
        return (int) context.positions.getStartPosition(tree);
    }

    int end(Tree tree) {
        return (int) context.positions.getEndPosition(tree);
    }

    String text(Tree tree) {
        return text.substring(start(tree), end(tree));
    }
}
