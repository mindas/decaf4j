package decaf4j.analysis;

import static decaf4j.analysis.Inspector.fix;
import static decaf4j.analysis.Inspector.pure;
import static decaf4j.analysis.Inspector.strip;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import decaf4j.analysis.FileAnalysis.Edit;
import decaf4j.analysis.FileAnalysis.Fix;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

/**
 * The inspections for probable bugs: code that compiles but most likely does not do what it says, as {@code ==} on
 * boxes, an array's {@code toString()} or a result thrown away. {@link Inspector} calls each at the trees it is about.
 */
final class BugChecks {

    /**
     * Classes whose objects are values, which {@code ==} compares wrongly.
     */
    private static final Set<String> VALUE_TYPES = Set.of(
        "java.lang.Integer",
        "java.lang.Long",
        "java.lang.Short",
        "java.lang.Byte",
        "java.lang.Character",
        "java.lang.Double",
        "java.lang.Float",
        "java.math.BigDecimal",
        "java.math.BigInteger",
        "java.util.Optional",
        "java.time.LocalDate",
        "java.time.LocalTime",
        "java.time.LocalDateTime",
        "java.time.Instant",
        "java.time.Duration",
        "java.time.Period",
        "java.time.ZonedDateTime",
        "java.time.OffsetDateTime"
    );

    /**
     * Immutable classes, whose methods return a new value rather than change the object.
     */
    private static final Set<String> IMMUTABLE_TYPES = Set.of(
        "java.lang.String",
        "java.math.BigDecimal",
        "java.math.BigInteger",
        "java.time.LocalDate",
        "java.time.LocalTime",
        "java.time.LocalDateTime",
        "java.time.Instant",
        "java.time.Duration",
        "java.time.Period",
        "java.time.ZonedDateTime",
        "java.time.OffsetDateTime",
        "java.time.OffsetTime",
        "java.time.Year",
        "java.time.YearMonth",
        "java.time.MonthDay"
    );

    /**
     * Unicode's directional formatting characters, which make text show in another order than it is in.
     */
    private static final String BIDI = "؜‎‏‪‫‬‭‮⁦⁧⁨⁩";

    /**
     * Names a catch parameter is given to say that the exception is ignored on purpose.
     */
    private static final Set<String> IGNORED_NAMES = Set.of("_", "ignored", "ignore", "expected", "unused");

    private final Inspector in;

    BugChecks(Inspector in) {
        this.in = in;
    }

    void checkBinary(BinaryTree tree) {
        switch (tree.getKind()) {
            case EQUAL_TO, NOT_EQUAL_TO -> {
                checkValueEquality(tree);
                checkNaN(tree);
            }
            case PLUS -> checkArrayConcatenation(tree);
            case AND, OR -> checkShortCircuit(tree);
            case MULTIPLY -> checkOverflow(tree);
            case DIVIDE -> checkIntegerDivision(tree);
            default -> {
            }
        }
        checkIdenticalOperands(tree);
    }

    void checkInvocation(MethodInvocationTree tree) {
        checkArrayMethod(tree);
        checkArrayPrinted(tree);
        checkThreadRun(tree);
    }

    /**
     * {@code a == b} on boxes and other values becomes {@code Objects.equals(a, b)}.
     */
    private void checkValueEquality(BinaryTree tree) {
        if (!in.on(Inspection.VALUE_EQUALITY) ||
            !isValue(in.typeOf(tree.getLeftOperand())) ||
            !isValue(in.typeOf(tree.getRightOperand()))) {
            return;
        }
        var edits = new ArrayList<Edit>();
        var objects = in.nameFor(in.context.elements.getTypeElement("java.util.Objects"), edits);
        var negated = tree.getKind() == Tree.Kind.NOT_EQUAL_TO;
        var fixes = new ArrayList<Fix>();
        if (objects != null) {
            var call = objects + ".equals(" + in.text(tree.getLeftOperand()) + ", " + in.text(tree.getRightOperand()) + ")";
            edits.add(in.edit(in.start(tree), in.end(tree), negated ? "!" + call : call));
            fixes.add(new Fix("Replace with Objects.equals()", edits));
        }
        var type = ((DeclaredType) in.typeOf(tree.getLeftOperand())).asElement().getSimpleName();
        var message = type + " values compared with " + (negated ? "!=" : "==") + ", which compares whether they are the same object";
        in.report(Inspection.VALUE_EQUALITY, in.start(tree), in.end(tree), message, fixes);
    }

    private boolean isValue(TypeMirror type) {
        return (type instanceof DeclaredType declared) &&
            (declared.asElement() instanceof TypeElement element) &&
            VALUE_TYPES.contains(element.getQualifiedName().toString());
    }

    /**
     * {@code x == Double.NaN} becomes {@code Double.isNaN(x)}.
     */
    private void checkNaN(BinaryTree tree) {
        if (!in.on(Inspection.NAN_COMPARISON)) {
            return;
        }
        ExpressionTree other;
        String owner;
        if ((owner = nanOwner(tree.getRightOperand())) != null) {
            other = tree.getLeftOperand();
        } else if ((owner = nanOwner(tree.getLeftOperand())) != null) {
            other = tree.getRightOperand();
        } else {
            return;
        }
        var negated = tree.getKind() == Tree.Kind.NOT_EQUAL_TO;
        var call = owner + ".isNaN(" + in.text(strip(other)) + ")";
        var fix = fix("Replace with " + owner + ".isNaN()", in.edit(in.start(tree), in.end(tree), negated ? "!" + call : call));
        var message = "Nothing equals NaN, NaN included: this is always " + negated + ", use " + owner + ".isNaN()";
        in.report(Inspection.NAN_COMPARISON, in.start(tree), in.end(tree), message, List.of(fix));
    }

    /**
     * {@code Double} or {@code Float} when {@code tree} is its {@code NaN}, else null.
     */
    private String nanOwner(ExpressionTree tree) {
        if ((in.elementOf(strip(tree)) instanceof VariableElement field) &&
            field.getSimpleName().contentEquals("NaN") &&
            (field.getEnclosingElement() instanceof TypeElement owner) &&
            (owner.getQualifiedName().contentEquals("java.lang.Double") || owner.getQualifiedName().contentEquals("java.lang.Float"))) {
            return owner.getSimpleName().toString();
        }
        return null;
    }

    /**
     * {@code a == a}, {@code a - a}, {@code a && a}: no calls among them, and not {@code x != x} on a floating point
     * number, which is how NaN is told.
     */
    private void checkIdenticalOperands(BinaryTree tree) {
        if (!in.on(Inspection.IDENTICAL_OPERANDS)) {
            return;
        }
        var compares = switch (tree.getKind()) {
            case EQUAL_TO, NOT_EQUAL_TO, LESS_THAN, GREATER_THAN, LESS_THAN_EQUAL, GREATER_THAN_EQUAL -> true;
            case MINUS, DIVIDE, REMAINDER, CONDITIONAL_AND, CONDITIONAL_OR, AND, OR, XOR -> false;
            default -> null;
        };
        if (compares == null) {
            return;
        }
        var left = strip(tree.getLeftOperand());
        var right = strip(tree.getRightOperand());
        if (!plain(left) || !squeezed(in.text(left)).equals(squeezed(in.text(right)))) {
            return;
        }
        var type = in.typeOf(tree.getLeftOperand());
        if (compares && (type != null) && ((type.getKind() == TypeKind.DOUBLE) || (type.getKind() == TypeKind.FLOAT))) {
            return;
        }
        var message = "Both sides are " + Inspector.shortened(in.text(left)) + ": the result never changes, perhaps one is a typo";
        in.report(Inspection.IDENTICAL_OPERANDS, in.start(tree), in.end(tree), message, List.of());
    }

    /**
     * Whether {@code tree} is names and literals only, which give the same value each time.
     */
    private static boolean plain(ExpressionTree tree) {
        return switch (tree) {
            case LiteralTree _, IdentifierTree _ -> true;
            case MemberSelectTree select -> plain(strip(select.getExpression()));
            default -> false;
        };
    }

    private static String squeezed(String code) {
        return code.replaceAll("\\s+", "");
    }

    /**
     * {@code a & b} and {@code a | b} on booleans become {@code &&} and {@code ||} when the right side changes nothing.
     */
    private void checkShortCircuit(BinaryTree tree) {
        var type = in.typeOf(tree);
        if (!in.on(Inspection.NON_SHORT_CIRCUIT) || (type == null) || (type.getKind() != TypeKind.BOOLEAN)) {
            return;
        }
        var single = (tree.getKind() == Tree.Kind.AND) ? "&" : "|";
        var at = in.text.indexOf(single, in.end(tree.getLeftOperand()));
        if ((at < 0) || (at >= in.start(tree.getRightOperand()))) {
            return;
        }
        var fixes = new ArrayList<Fix>();
        if (pure(tree.getRightOperand())) {
            fixes.add(fix("Replace " + single + " with " + single + single, in.edit(at, at + 1, single + single)));
        }
        var message = single + " on booleans evaluates both sides; " + single + single + " stops when the left decides";
        in.report(Inspection.NON_SHORT_CIRCUIT, at, at + 1, message, fixes);
    }

    /**
     * {@code if (done = true)}: an assignment as a whole condition, which is boolean only when it assigns a boolean.
     */
    void checkCondition(ExpressionTree condition) {
        if (!in.on(Inspection.ASSIGNMENT_IN_CONDITION) || !(strip(condition) instanceof AssignmentTree assignment)) {
            return;
        }
        var type = in.typeOf(assignment);
        if ((type == null) || ((type.getKind() != TypeKind.BOOLEAN) && !in.isClass(type, "java.lang.Boolean"))) {
            return;
        }
        var at = in.text.indexOf('=', in.end(assignment.getVariable()));
        if ((at < 0) || (at >= in.start(assignment.getExpression()))) {
            return;
        }
        var fix = fix("Replace = with ==", in.edit(at, at + 1, "=="));
        var message = "The condition assigns " + in.text(assignment.getVariable()) + " rather than comparing it";
        in.report(Inspection.ASSIGNMENT_IN_CONDITION, in.start(assignment), in.end(assignment), message, List.of(fix));
    }

    /**
     * {@code long millis = days * 24 * 60 * 60 * 1000}: an int product, large enough to overflow, widened to a long only
     * after it has.
     */
    private void checkOverflow(BinaryTree tree) {
        if (!in.on(Inspection.INT_OVERFLOW) || (kindOf(in.typeOf(tree)) != TypeKind.INT) || isPartOfProduct()) {
            return;
        }
        if (widenedTo() != TypeKind.LONG) {
            return;
        }
        var operands = new ArrayList<ExpressionTree>();
        factors(tree, operands);
        var constant = 1L;
        var variable = false;
        for (var operand : operands) {
            var value = constantOf(operand);
            if (value == null) {
                variable = true;
            } else {
                if (Math.abs(constant) <= Integer.MAX_VALUE) {
                    constant *= value;
                }
            }
        }
        var overflows = (constant > Integer.MAX_VALUE) || (constant < Integer.MIN_VALUE);
        if (!overflows && !(variable && (Math.abs(constant) >= 1000))) {
            return;
        }
        var first = operands.getFirst();
        var firstText = in.text(first);
        Edit edit;
        if ((first instanceof LiteralTree literal) && (literal.getKind() == Tree.Kind.INT_LITERAL) && firstText.matches("\\d+")) {
            edit = in.edit(in.end(first), in.end(first), "L");
        } else {
            edit = in.edit(in.start(first), in.start(first), "(long) ");
        }
        var message = "The product is an int, which may overflow before it becomes a long";
        in.report(Inspection.INT_OVERFLOW, in.start(tree), in.end(tree), message, List.of(fix("Multiply as long", edit)));
    }

    /**
     * Whether the multiplication being visited is the left side of another int multiplication, which is checked as a
     * whole.
     */
    private boolean isPartOfProduct() {
        var path = in.getCurrentPath().getParentPath();
        while (path.getLeaf() instanceof ParenthesizedTree) {
            path = path.getParentPath();
        }
        return (path.getLeaf() instanceof BinaryTree parent) &&
            (parent.getKind() == Tree.Kind.MULTIPLY) &&
            (kindOf(in.context.trees.getTypeMirror(path)) == TypeKind.INT);
    }

    private void factors(ExpressionTree tree, List<ExpressionTree> into) {
        var inner = strip(tree);
        if ((inner instanceof BinaryTree product) && (product.getKind() == Tree.Kind.MULTIPLY)) {
            factors(product.getLeftOperand(), into);
            factors(product.getRightOperand(), into);
        } else {
            into.add(tree);
        }
    }

    /**
     * The value of an integer constant (a literal, or a {@code static final} field given one), or null.
     */
    private Long constantOf(ExpressionTree tree) {
        var inner = strip(tree);
        if ((inner instanceof LiteralTree literal) && (literal.getValue() instanceof Number number)) {
            return number.longValue();
        }
        if ((inner instanceof IdentifierTree || inner instanceof MemberSelectTree) &&
            (in.elementOf(inner) instanceof VariableElement variable) &&
            (variable.getConstantValue() instanceof Number number)) {
            return number.longValue();
        }
        return null;
    }

    /**
     * {@code double half = count / 2}: an integer quotient, its fraction dropped, widened to a floating point number
     * only after.
     */
    private void checkIntegerDivision(BinaryTree tree) {
        var kind = kindOf(in.typeOf(tree));
        if (!in.on(Inspection.INTEGER_DIVISION) || ((kind != TypeKind.INT) && (kind != TypeKind.LONG))) {
            return;
        }
        var target = widenedTo();
        if ((target != TypeKind.DOUBLE) && (target != TypeKind.FLOAT)) {
            return;
        }
        var dividend = constantOf(tree.getLeftOperand());
        var divisor = constantOf(tree.getRightOperand());
        if ((dividend != null) && (divisor != null) && (divisor != 0) && (dividend % divisor == 0)) {
            return;
        }
        var left = tree.getLeftOperand();
        var leftText = in.text(left);
        var floating = (target == TypeKind.DOUBLE) ? "double" : "float";
        Edit edit;
        if ((strip(left) == left) && (left instanceof LiteralTree) && leftText.matches("\\d+")) {
            edit = in.edit(in.start(left), in.end(left), leftText + ((target == TypeKind.DOUBLE) ? ".0" : "f"));
        } else {
            edit = in.edit(in.start(left), in.start(left), "(" + floating + ") ");
        }
        var message = "Integer division drops the fraction before the result becomes a " + floating;
        in.report(Inspection.INTEGER_DIVISION, in.start(tree), in.end(tree), message, List.of(fix("Divide as " + floating, edit)));
    }

    /**
     * The primitive type the expression being visited is converted to where it is used (a variable it initializes, a
     * variable it is assigned to, a method it is returned from, an operation or cast it is in), or null.
     */
    private TypeKind widenedTo() {
        var child = in.getCurrentPath().getLeaf();
        var path = in.getCurrentPath().getParentPath();
        while (path.getLeaf() instanceof ParenthesizedTree) {
            child = path.getLeaf();
            path = path.getParentPath();
        }
        var parent = path.getLeaf();
        var operand = child;
        return switch (parent) {
            case VariableTree variable when variable.getInitializer() == operand -> kindOf(in.context.trees.getTypeMirror(path));
            case AssignmentTree assignment when assignment.getExpression() == operand -> kindOf(in.context.trees.getTypeMirror(path));
            case BinaryTree _, TypeCastTree _ -> kindOf(in.context.trees.getTypeMirror(path));
            case ReturnTree _ -> returnKind(path);
            default -> null;
        };
    }

    private TypeKind returnKind(TreePath path) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() instanceof LambdaExpressionTree || at.getLeaf() instanceof ClassTree) {
                return null;
            }
            if (at.getLeaf() instanceof MethodTree method) {
                if (method.getReturnType() == null) {
                    return null;
                }
                return kindOf(in.context.trees.getTypeMirror(new TreePath(at, method.getReturnType())));
            }
        }
        return null;
    }

    private static TypeKind kindOf(TypeMirror type) {
        return (type == null) ? null : type.getKind();
    }

    /**
     * {@code a.equals(b)}, {@code a.hashCode()} and {@code a.toString()} on an array become {@code Arrays}' methods.
     */
    private void checkArrayMethod(MethodInvocationTree tree) {
        if (!(tree.getMethodSelect() instanceof MemberSelectTree select) ||
            !(in.typeOf(select.getExpression()) instanceof ArrayType array)) {
            return;
        }
        var name = select.getIdentifier().toString();
        var arguments = tree.getArguments();
        var deep = array.getComponentType() instanceof ArrayType;
        Inspection inspection;
        String method;
        if (name.equals("equals") && (arguments.size() == 1)) {
            inspection = Inspection.ARRAY_EQUALS;
            method = deep ? "deepEquals" : "equals";
        } else if (name.equals("hashCode") && arguments.isEmpty()) {
            inspection = Inspection.ARRAY_HASH_CODE;
            method = deep ? "deepHashCode" : "hashCode";
        } else if (name.equals("toString") && arguments.isEmpty()) {
            inspection = Inspection.ARRAY_TO_STRING;
            method = deep ? "deepToString" : "toString";
        } else {
            return;
        }
        if (!in.on(inspection)) {
            return;
        }
        var fixes = new ArrayList<Fix>();
        var edits = new ArrayList<Edit>();
        var arrays = in.nameFor(in.context.elements.getTypeElement("java.util.Arrays"), edits);
        var argumentIsArray = arguments.isEmpty() || (in.typeOf(arguments.getFirst()) instanceof ArrayType);
        if ((arrays != null) && argumentIsArray) {
            var values = in.text(select.getExpression()) + (arguments.isEmpty() ? "" : ", " + in.text(arguments.getFirst()));
            edits.add(in.edit(in.start(tree), in.end(tree), arrays + "." + method + "(" + values + ")"));
            fixes.add(new Fix("Replace with Arrays." + method + "()", edits));
        }
        var message = "An array's " + name + "() goes by its identity, not its elements: use Arrays." + method + "()";
        in.report(inspection, in.start(tree), in.end(tree), message, fixes);
    }

    /**
     * An array added to a string, which gives its type and identity.
     */
    private void checkArrayConcatenation(BinaryTree tree) {
        if (!in.on(Inspection.ARRAY_TO_STRING) || !in.isClass(in.typeOf(tree), "java.lang.String")) {
            return;
        }
        for (var operand : List.of(tree.getLeftOperand(), tree.getRightOperand())) {
            reportArrayAsText(operand, "An array added to a string gives its type and identity, not its elements");
        }
    }

    /**
     * An array printed or turned into a string by {@code String.valueOf}: a {@code char[]} prints its characters, any
     * other array its type and identity.
     */
    private void checkArrayPrinted(MethodInvocationTree tree) {
        if (!in.on(Inspection.ARRAY_TO_STRING) ||
            (tree.getArguments().size() != 1) ||
            !(in.elementOf(tree) instanceof ExecutableElement method) ||
            !(method.getEnclosingElement() instanceof TypeElement owner)) {
            return;
        }
        var name = method.getSimpleName().toString();
        var owned = owner.getQualifiedName().toString();
        var prints = (name.equals("print") || name.equals("println")) &&
            (owned.equals("java.io.PrintStream") || owned.equals("java.io.PrintWriter"));
        var converts = name.equals("valueOf") && owned.equals("java.lang.String");
        if (!prints && !converts) {
            return;
        }
        var argument = tree.getArguments().getFirst();
        if ((in.typeOf(argument) instanceof ArrayType array) && (array.getComponentType().getKind() != TypeKind.CHAR)) {
            var message = "An array " + (prints ? "printed" : "made a string") + " gives its type and identity, not its elements";
            reportArrayAsText(argument, message);
        }
    }

    private void reportArrayAsText(ExpressionTree operand, String message) {
        if (!(in.typeOf(operand) instanceof ArrayType array)) {
            return;
        }
        var method = (array.getComponentType() instanceof ArrayType) ? "deepToString" : "toString";
        var edits = new ArrayList<Edit>();
        var arrays = in.nameFor(in.context.elements.getTypeElement("java.util.Arrays"), edits);
        var fixes = new ArrayList<Fix>();
        if (arrays != null) {
            edits.add(in.edit(in.start(operand), in.end(operand), arrays + "." + method + "(" + in.text(strip(operand)) + ")"));
            fixes.add(new Fix("Wrap in Arrays." + method + "()", edits));
        }
        in.report(Inspection.ARRAY_TO_STRING, in.start(operand), in.end(operand), message, fixes);
    }

    /**
     * {@code thread.run()} runs the thread's code here rather than on the thread.
     */
    private void checkThreadRun(MethodInvocationTree tree) {
        if (!in.on(Inspection.THREAD_RUN) ||
            !tree.getArguments().isEmpty() ||
            !(tree.getMethodSelect() instanceof MemberSelectTree select) ||
            !select.getIdentifier().contentEquals("run") ||
            in.text(select.getExpression()).equals("super") ||
            !in.isSubtype(in.typeOf(select.getExpression()), "java.lang.Thread")) {
            return;
        }
        var at = in.end(select) - "run".length();
        var fix = fix("Replace run() with start()", in.edit(at, in.end(select), "start"));
        var message = "run() runs the thread's code on this thread: start() runs it on its own";
        in.report(Inspection.THREAD_RUN, at, in.end(tree), message, List.of(fix));
    }

    /**
     * {@code new StringBuilder('x')}, which takes the char as its capacity.
     */
    void checkNewClass(NewClassTree tree) {
        if (!in.on(Inspection.STRING_BUILDER_CHAR) || (tree.getArguments().size() != 1)) {
            return;
        }
        var type = in.typeOf(tree);
        if (!in.isClass(type, "java.lang.StringBuilder") && !in.isClass(type, "java.lang.StringBuffer")) {
            return;
        }
        var argument = tree.getArguments().getFirst();
        if (kindOf(in.typeOf(argument)) != TypeKind.CHAR) {
            return;
        }
        String replacement;
        if (strip(argument) instanceof LiteralTree literal && (literal.getKind() == Tree.Kind.CHAR_LITERAL)) {
            var inner = in.text(literal);
            inner = inner.substring(1, inner.length() - 1);
            if (inner.equals("\\'")) {
                inner = "'";
            } else if (inner.equals("\"")) {
                inner = "\\\"";
            }
            replacement = "\"" + inner + "\"";
        } else {
            replacement = "String.valueOf(" + in.text(argument) + ")";
        }
        var fix = fix("Replace with " + replacement, in.edit(in.start(argument), in.end(argument), replacement));
        var message = "A char given to " + ((DeclaredType) type).asElement().getSimpleName() + " is its capacity, not its text";
        in.report(Inspection.STRING_BUILDER_CHAR, in.start(argument), in.end(argument), message, List.of(fix));
    }

    /**
     * A statement that is only a value: an exception created and not thrown, or the result of a method of an immutable
     * class or of a stream thrown away.
     */
    void checkStatement(ExpressionStatementTree tree) {
        var expression = tree.getExpression();
        if ((expression instanceof NewClassTree created) &&
            in.on(Inspection.EXCEPTION_NOT_THROWN) &&
            in.isSubtype(in.typeOf(created), "java.lang.Throwable")) {
            var fix = fix("Throw it", in.edit(in.start(created), in.start(created), "throw "));
            var message = "The exception is created but not thrown";
            in.report(Inspection.EXCEPTION_NOT_THROWN, in.start(created), in.end(created), message, List.of(fix));
            return;
        }
        if ((expression instanceof MethodInvocationTree call) && in.on(Inspection.RESULT_IGNORED)) {
            checkResultIgnored(call);
        }
    }

    private void checkResultIgnored(MethodInvocationTree call) {
        if (!(in.elementOf(call) instanceof ExecutableElement method) ||
            method.getModifiers().contains(Modifier.STATIC) ||
            (method.getReturnType().getKind() == TypeKind.VOID) ||
            !(method.getEnclosingElement() instanceof TypeElement owner) ||
            !(call.getMethodSelect() instanceof MemberSelectTree select)) {
            return;
        }
        var ownerName = owner.getQualifiedName().toString();
        var name = method.getSimpleName().toString();
        var lost = IMMUTABLE_TYPES.contains(ownerName) ||
            in.isSubtype(in.typeOf(call), "java.util.stream.BaseStream") ||
            (ownerName.equals("java.util.Optional") && !name.equals("get") && !name.startsWith("orElseThrow") && !name.startsWith("if"));
        if (!lost) {
            return;
        }
        var fixes = new ArrayList<Fix>();
        var receiver = strip(select.getExpression());
        var target = in.elementOf(receiver);
        var callType = in.typeOf(call);
        if ((receiver instanceof IdentifierTree || receiver instanceof MemberSelectTree) &&
            (target instanceof VariableElement variable) &&
            isVariable(variable) &&
            !variable.getModifiers().contains(Modifier.FINAL) &&
            (callType != null) &&
            in.context.types.isAssignable(callType, variable.asType()) &&
            !insideLambda()) {
            var assignee = in.text(receiver);
            fixes.add(fix("Assign the result to " + assignee, in.edit(in.start(call), in.start(call), assignee + " = ")));
        }
        var message = name + "() returns a new value and changes nothing itself: its result is lost";
        in.report(Inspection.RESULT_IGNORED, in.start(call), in.end(call), message, fixes);
    }

    private static boolean isVariable(VariableElement variable) {
        return switch (variable.getKind()) {
            case LOCAL_VARIABLE, PARAMETER, FIELD -> true;
            default -> false;
        };
    }

    private boolean insideLambda() {
        for (var path = in.getCurrentPath(); path != null; path = path.getParentPath()) {
            if (path.getLeaf() instanceof LambdaExpressionTree) {
                return true;
            }
            if (path.getLeaf() instanceof MethodTree || path.getLeaf() instanceof ClassTree) {
                return false;
            }
        }
        return false;
    }

    /**
     * {@code throw new X("failed")} in a catch block that does nothing else with the exception it caught.
     */
    void checkLostCause(ThrowTree tree) {
        if (!in.on(Inspection.LOST_CAUSE) ||
            !(strip(tree.getExpression()) instanceof NewClassTree created) ||
            (created.getClassBody() != null)) {
            return;
        }
        CatchTree handler = null;
        for (var path = in.getCurrentPath(); path != null; path = path.getParentPath()) {
            var leaf = path.getLeaf();
            if (leaf instanceof CatchTree found) {
                handler = found;
                break;
            }
            if (leaf instanceof LambdaExpressionTree || leaf instanceof MethodTree || leaf instanceof ClassTree) {
                return;
            }
        }
        if (handler == null) {
            return;
        }
        var caught = handler.getParameter().getName().toString();
        if (caught.equals("_") || caught.isEmpty() || mentions(handler.getBlock(), caught)) {
            return;
        }
        var fixes = new ArrayList<Fix>();
        var arguments = created.getArguments();
        var type = (in.typeOf(created) instanceof DeclaredType declared) ? (TypeElement) declared.asElement() : null;
        var message = (arguments.size() == 1) && in.isClass(in.typeOf(arguments.getFirst()), "java.lang.String");
        if ((type != null) && message && hasConstructor(type, true)) {
            var after = in.end(arguments.getFirst());
            fixes.add(fix("Pass " + caught + " as the cause", in.edit(after, after, ", " + caught)));
        } else if ((type != null) && arguments.isEmpty() && hasConstructor(type, false) && (in.text.charAt(in.end(created) - 1) == ')')) {
            var at = in.end(created) - 1;
            fixes.add(fix("Pass " + caught + " as the cause", in.edit(at, at, caught)));
        }
        var lost = "The caught " + caught + " is lost: the new exception does not carry it as its cause";
        in.report(Inspection.LOST_CAUSE, in.start(created), in.end(created.getIdentifier()), lost, fixes);
    }

    private static boolean mentions(Tree tree, String name) {
        var found = new boolean[1];
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree identifier, Void unused) {
                if (identifier.getName().contentEquals(name)) {
                    found[0] = true;
                }
                return null;
            }
        }.scan(tree, null);
        return found[0];
    }

    /**
     * Whether {@code type} has a public constructor taking a message and a cause, or just a cause.
     */
    private boolean hasConstructor(TypeElement type, boolean withMessage) {
        var string = in.context.elements.getTypeElement("java.lang.String").asType();
        var throwable = in.context.elements.getTypeElement("java.lang.Throwable").asType();
        for (var constructor : ElementFilter.constructorsIn(type.getEnclosedElements())) {
            var parameters = constructor.getParameters();
            if (!constructor.getModifiers().contains(Modifier.PUBLIC)) {
                continue;
            }
            if (withMessage &&
                (parameters.size() == 2) &&
                in.context.types.isSameType(parameters.get(0).asType(), string) &&
                in.context.types.isSameType(parameters.get(1).asType(), throwable)) {
                return true;
            }
            if (!withMessage && (parameters.size() == 1) && in.context.types.isSameType(parameters.getFirst().asType(), throwable)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A catch block with no code and no comment.
     */
    void checkEmptyCatch(CatchTree tree) {
        var block = tree.getBlock();
        var name = tree.getParameter().getName().toString();
        if (!in.on(Inspection.EMPTY_CATCH) ||
            !block.getStatements().isEmpty() ||
            IGNORED_NAMES.contains(name) ||
            name.isEmpty() ||
            !in.hasPosition(block) ||
            !in.text.substring(in.start(block) + 1, in.end(block) - 1).isBlank()) {
            return;
        }
        var fixes = new ArrayList<Fix>();
        var nameAt = in.wordAt(name, in.end(tree.getParameter().getType()));
        if ((in.release >= 22) && (nameAt >= 0)) {
            fixes.add(fix("Rename " + name + " to _", in.edit(nameAt, nameAt + name.length(), "_")));
        }
        var message = "The exception is caught and ignored without a word";
        in.report(Inspection.EMPTY_CATCH, in.start(tree), in.start(tree) + "catch".length(), message, fixes);
    }

    /**
     * {@code x = x}: in a constructor or setter, most likely a field meant to take the parameter of the same name.
     */
    void checkSelfAssignment(AssignmentTree tree) {
        if (!in.on(Inspection.SELF_ASSIGNMENT)) {
            return;
        }
        var target = strip(tree.getVariable());
        var value = strip(tree.getExpression());
        if (!simpleName(target) || !simpleName(value)) {
            return;
        }
        var element = in.elementOf(target);
        if ((element == null) || (element != in.elementOf(value))) {
            return;
        }
        var name = element.getSimpleName().toString();
        var fixes = new ArrayList<Fix>();
        var owner = in.enclosingClass();
        var kind = element.getKind();
        var local = (kind == ElementKind.PARAMETER) || (kind == ElementKind.LOCAL_VARIABLE);
        if (local && (owner != null) && (target instanceof IdentifierTree)) {
            for (var field : ElementFilter.fieldsIn(owner.getEnclosedElements())) {
                if (field.getSimpleName().contentEquals(name)) {
                    var qualifier = field.getModifiers().contains(Modifier.STATIC) ? owner.getSimpleName() + "." : "this.";
                    fixes.add(fix("Assign to " + qualifier + name, in.edit(in.start(target), in.start(target), qualifier)));
                }
            }
        }
        if (in.getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree statement) {
            fixes.add(fix("Remove the assignment", in.deletion(in.start(statement), in.end(statement))));
        }
        var message = name + " is assigned to itself";
        in.report(Inspection.SELF_ASSIGNMENT, in.start(tree), in.end(tree), message, fixes);
    }

    /**
     * Whether {@code tree} is a name, or a name after {@code this.}.
     */
    private static boolean simpleName(ExpressionTree tree) {
        if (tree instanceof IdentifierTree) {
            return true;
        }
        return (tree instanceof MemberSelectTree select) &&
            (strip(select.getExpression()) instanceof IdentifierTree qualifier) &&
            qualifier.getName().contentEquals("this");
    }

    /**
     * {@code boolean equals(Shop other)}, which overloads {@code equals(Object)} rather than overriding it.
     */
    void checkEqualsOverload(MethodTree tree, Element element) {
        if (!in.on(Inspection.EQUALS_NOT_OVERRIDING) ||
            !(element instanceof ExecutableElement method) ||
            !method.getSimpleName().contentEquals("equals") ||
            method.getModifiers().contains(Modifier.STATIC) ||
            (method.getParameters().size() != 1) ||
            (method.getReturnType().getKind() != TypeKind.BOOLEAN) ||
            in.isClass(method.getParameters().getFirst().asType(), "java.lang.Object") ||
            !in.hasPosition(tree.getReturnType())) {
            return;
        }
        var nameAt = in.wordAt("equals", in.end(tree.getReturnType()));
        if (nameAt < 0) {
            return;
        }
        var parameter = in.text(tree.getParameters().getFirst().getType());
        var message = "equals(" + parameter + ") overloads equals(Object) rather than overriding it";
        in.report(Inspection.EQUALS_NOT_OVERRIDING, nameAt, nameAt + "equals".length(), message, List.of());
    }

    /**
     * Unicode's direction controls anywhere in the file, which can make code read other than it compiles.
     */
    void checkBidiCharacters() {
        if (!in.on(Inspection.BIDI_CHARACTERS)) {
            return;
        }
        for (var at = 0; at < in.text.length(); at++) {
            var c = in.text.charAt(at);
            if (BIDI.indexOf(c) >= 0) {
                var escape = String.format("\\u%04X", (int) c);
                var fix = fix("Replace with " + escape, in.edit(at, at + 1, escape));
                var message = String.format("Unicode direction control U+%04X: the code may not read as it compiles", (int) c);
                in.report(Inspection.BIDI_CHARACTERS, at, at + 1, message, List.of(fix));
            }
        }
    }
}
