package decaf4j.analysis;

import static decaf4j.analysis.Inspector.binds;
import static decaf4j.analysis.Inspector.fix;
import static decaf4j.analysis.Inspector.shortened;
import static decaf4j.analysis.Inspector.single;
import static decaf4j.analysis.Inspector.strip;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import decaf4j.analysis.FileAnalysis.Edit;
import decaf4j.analysis.FileAnalysis.Fix;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.ElementFilter;

/**
 * The inspections for code that can say the same more simply: a conditional that is a boolean expression, an if
 * inside an if, a jump that goes where the code goes anyway, a call with a plainer equivalent. {@link Inspector} calls
 * each at the trees it is about.
 */
final class SimplifyChecks {

    private final Inspector in;

    SimplifyChecks(Inspector in) {
        this.in = in;
    }

    void checkConditional(ConditionalExpressionTree tree) {
        checkSimplifiableConditional(tree);
        checkOptionalOrElse(tree);
    }

    void checkInvocation(MethodInvocationTree tree) {
        checkEqualsIgnoreCase(tree);
        checkStringCall(tree);
        checkStreamForEach(tree);
        checkSizedArray(tree);
    }

    /**
     * {@code c ? true : false} is {@code c}, {@code c ? x : false} is {@code c && x}, and so on.
     */
    private void checkSimplifiableConditional(ConditionalExpressionTree tree) {
        if (!in.on(Inspection.SIMPLIFIABLE_CONDITIONAL) ||
            !isBoolean(tree) ||
            !isBoolean(tree.getTrueExpression()) ||
            !isBoolean(tree.getFalseExpression())) {
            return;
        }
        var condition = tree.getCondition();
        var whenTrue = literal(tree.getTrueExpression());
        var whenFalse = literal(tree.getFalseExpression());
        String simpler;
        if ((whenTrue != null) && (whenFalse != null)) {
            if (whenTrue.equals(whenFalse)) {
                return;
            }
            simpler = whenTrue ? in.text(strip(condition)) : in.negate(condition);
        } else if (whenFalse != null) {
            var test = whenFalse ? in.negate(condition) : operand(condition);
            simpler = test + (whenFalse ? " || " : " && ") + operand(tree.getTrueExpression());
        } else if (whenTrue != null) {
            var test = whenTrue ? operand(condition) : in.negate(condition);
            simpler = test + (whenTrue ? " || " : " && ") + operand(tree.getFalseExpression());
        } else {
            return;
        }
        var fix = fix("Simplify to " + shortened(simpler), in.edit(in.start(tree), in.end(tree), simpler));
        var message = "The conditional can be a boolean expression";
        in.report(Inspection.SIMPLIFIABLE_CONDITIONAL, in.start(tree), in.end(tree), message, List.of(fix));
    }

    private boolean isBoolean(Tree tree) {
        var type = in.typeOf(tree);
        return (type != null) && (type.getKind() == TypeKind.BOOLEAN);
    }

    private static Boolean literal(ExpressionTree tree) {
        if ((strip(tree) instanceof LiteralTree literal) && (literal.getKind() == Tree.Kind.BOOLEAN_LITERAL)) {
            return (Boolean) literal.getValue();
        }
        return null;
    }

    /**
     * An operand of {@code &&} or {@code ||}: in parentheses unless it binds tighter than them both.
     */
    private String operand(ExpressionTree tree) {
        var inner = strip(tree);
        if (binds(inner) || (inner instanceof UnaryTree)) {
            return in.text(inner);
        }
        if (inner instanceof BinaryTree binary) {
            return switch (binary.getKind()) {
                case CONDITIONAL_OR, CONDITIONAL_AND -> "(" + in.text(inner) + ")";
                default -> in.text(inner);
            };
        }
        return "(" + in.text(inner) + ")";
    }

    /**
     * {@code o.isPresent() ? o.get() : other} is {@code o.orElse(other)}.
     */
    private void checkOptionalOrElse(ConditionalExpressionTree tree) {
        if (!in.on(Inspection.OPTIONAL_OR_ELSE)) {
            return;
        }
        var condition = strip(tree.getCondition());
        var negated = false;
        if ((condition instanceof UnaryTree unary) && (unary.getKind() == Tree.Kind.LOGICAL_COMPLEMENT)) {
            negated = true;
            condition = strip(unary.getExpression());
        }
        if (!(condition instanceof MethodInvocationTree test) ||
            !test.getArguments().isEmpty() ||
            !(test.getMethodSelect() instanceof MemberSelectTree select)) {
            return;
        }
        var name = select.getIdentifier().toString();
        if (name.equals("isEmpty")) {
            negated = !negated;
        } else if (!name.equals("isPresent")) {
            return;
        }
        var optional = strip(select.getExpression());
        if (!in.isClass(in.typeOf(optional), "java.util.Optional") ||
            !Inspector.pure(optional) ||
            (optional instanceof MethodInvocationTree)) {
            return;
        }
        var present = negated ? tree.getFalseExpression() : tree.getTrueExpression();
        var other = negated ? tree.getTrueExpression() : tree.getFalseExpression();
        if (!(strip(present) instanceof MethodInvocationTree get) ||
            !get.getArguments().isEmpty() ||
            !(get.getMethodSelect() instanceof MemberSelectTree getter) ||
            !(getter.getIdentifier().contentEquals("get") || getter.getIdentifier().contentEquals("orElseThrow")) ||
            !in.text(strip(getter.getExpression())).equals(in.text(optional))) {
            return;
        }
        var cheap = switch (strip(other)) {
            case LiteralTree _, IdentifierTree _ -> true;
            case MemberSelectTree member -> Inspector.pure(member);
            default -> false;
        };
        var replacement = in.text(optional) + (cheap ? ".orElse(" : ".orElseGet(() -> ") + in.text(strip(other)) + ")";
        var method = cheap ? "orElse()" : "orElseGet()";
        var fix = fix("Replace with " + method, in.edit(in.start(tree), in.end(tree), replacement));
        in.report(Inspection.OPTIONAL_OR_ELSE, in.start(tree), in.end(tree), "The conditional can be " + method, List.of(fix));
    }

    /**
     * {@code if (a) { if (b) { ... } }}, neither with an else, is {@code if (a && b) { ... }}.
     */
    void checkCollapsibleIf(IfTree outer) {
        if (!in.on(Inspection.COLLAPSIBLE_IF) ||
            (outer.getElseStatement() != null) ||
            !(single(outer.getThenStatement()) instanceof IfTree inner) ||
            (inner.getElseStatement() != null)) {
            return;
        }
        if ((in.getCurrentPath().getParentPath().getLeaf() instanceof IfTree parent) && (parent.getElseStatement() == outer)) {
            return;
        }
        if (outer.getThenStatement() instanceof BlockTree block) {
            var before = in.text.substring(in.start(block) + 1, in.start(inner));
            var after = in.text.substring(in.end(inner), in.end(block) - 1);
            if (!before.isBlank() || !after.isBlank()) {
                return;
            }
        }
        var outerIndent = in.indentAt(in.start(outer));
        var innerIndent = in.indentAt(in.start(inner));
        var unit = innerIndent.startsWith(outerIndent) ? innerIndent.substring(outerIndent.length()) : "";
        var body = Inspector.dedent(in.text(inner.getThenStatement()), unit);
        var merged = "if (" + operand(outer.getCondition()) + " && " + operand(inner.getCondition()) + ") " + body;
        var fix = fix("Merge the nested if", in.edit(in.start(outer), in.end(outer), merged));
        var message = "The if inside can be merged with this one";
        in.report(Inspection.COLLAPSIBLE_IF, in.start(outer), in.start(outer) + 2, message, List.of(fix));
    }

    /**
     * {@code return;} at the end of a method that returns nothing.
     */
    void checkRedundantReturn(MethodTree tree) {
        if (!in.on(Inspection.REDUNDANT_JUMP) || (tree.getBody() == null) || tree.getBody().getStatements().isEmpty()) {
            return;
        }
        var returnType = tree.getReturnType();
        var isVoid = (returnType == null) || ((in.typeOf(returnType) != null) && (in.typeOf(returnType).getKind() == TypeKind.VOID));
        var last = tree.getBody().getStatements().getLast();
        if (isVoid && (last instanceof ReturnTree returned) && (returned.getExpression() == null) && in.hasPosition(returned)) {
            var fix = fix("Remove the return", in.deletion(in.start(returned), in.end(returned)));
            var message = "return; at the end of the method is not needed";
            in.report(Inspection.REDUNDANT_JUMP, in.start(returned), in.end(returned), message, List.of(fix));
        }
    }

    /**
     * {@code continue;} at the end of a loop's body.
     */
    void checkRedundantContinue(StatementTree body) {
        if (!in.on(Inspection.REDUNDANT_JUMP) || !(body instanceof BlockTree block) || block.getStatements().isEmpty()) {
            return;
        }
        if ((block.getStatements().getLast() instanceof ContinueTree jump) && (jump.getLabel() == null) && in.hasPosition(jump)) {
            var fix = fix("Remove the continue", in.deletion(in.start(jump), in.end(jump)));
            var message = "continue; at the end of the loop is not needed";
            in.report(Inspection.REDUNDANT_JUMP, in.start(jump), in.end(jump), message, List.of(fix));
        }
    }

    /**
     * {@code int total = a + b; return total;} is {@code return a + b;}.
     */
    void checkReturnedVariable(StatementTree statement, StatementTree next) {
        if (!in.on(Inspection.RETURNED_VARIABLE) ||
            !(statement instanceof VariableTree variable) ||
            (variable.getInitializer() == null) ||
            !variable.getModifiers().getAnnotations().isEmpty() ||
            !(next instanceof ReturnTree returned) ||
            (returned.getExpression() == null) ||
            !(strip(returned.getExpression()) instanceof IdentifierTree name) ||
            !name.getName().contentEquals(variable.getName()) ||
            !in.hasPosition(variable) ||
            !in.singleDeclaration(variable)) {
            return;
        }
        var initializer = strip(variable.getInitializer());
        var element = in.elementOf(variable);
        if ((element == null) ||
            (element != in.elementOf(name)) ||
            ((initializer instanceof NewArrayTree array) && (array.getType() == null))) {
            return;
        }
        if (in.takesTargetType(initializer) && !declaredAsReturned(variable)) {
            return;
        }
        if (!in.text.substring(in.end(variable), in.start(returned)).isBlank()) {
            return;
        }
        var replacement = "return " + in.text(variable.getInitializer()) + ";";
        var fix = fix("Return the value directly", in.edit(in.start(variable), in.end(returned), replacement));
        var message = variable.getName() + " is only returned: return its value directly";
        in.report(Inspection.RETURNED_VARIABLE, in.start(name), in.end(name), message, List.of(fix));
    }

    /**
     * Whether a variable's declared type is the type the method it is in returns, so that its initializer gets the same
     * type from either.
     */
    private boolean declaredAsReturned(VariableTree variable) {
        for (var path = in.getCurrentPath(); path != null; path = path.getParentPath()) {
            if (path.getLeaf() instanceof LambdaExpressionTree) {
                return false;
            }
            if (path.getLeaf() instanceof MethodTree method) {
                var declared = variable.getType();
                return (method.getReturnType() != null) &&
                    in.hasPosition(declared) &&
                    in.text(declared).equals(in.text(method.getReturnType()));
            }
        }
        return false;
    }

    /**
     * {@code a.toLowerCase().equals(b.toLowerCase())} is {@code a.equalsIgnoreCase(b)}.
     */
    private void checkEqualsIgnoreCase(MethodInvocationTree tree) {
        if (!in.on(Inspection.EQUALS_IGNORE_CASE) ||
            !(tree.getMethodSelect() instanceof MemberSelectTree select) ||
            !select.getIdentifier().contentEquals("equals") ||
            (tree.getArguments().size() != 1)) {
            return;
        }
        var left = caseChanged(select.getExpression());
        var right = caseChanged(tree.getArguments().getFirst());
        if ((left == null) || (right == null) || !left.getIdentifier().contentEquals(right.getIdentifier())) {
            return;
        }
        var replacement = in.receiver(left.getExpression()) + ".equalsIgnoreCase(" + in.text(right.getExpression()) + ")";
        var fix = fix("Replace with equalsIgnoreCase()", in.edit(in.start(tree), in.end(tree), replacement));
        in.report(Inspection.EQUALS_IGNORE_CASE, in.start(tree), in.end(tree), "The comparison can be equalsIgnoreCase()", List.of(fix));
    }

    /**
     * The {@code s.toLowerCase} of {@code s.toLowerCase()} (or {@code toUpperCase}) on a string, or null.
     */
    private MemberSelectTree caseChanged(ExpressionTree tree) {
        if ((strip(tree) instanceof MethodInvocationTree call) &&
            call.getArguments().isEmpty() &&
            (call.getMethodSelect() instanceof MemberSelectTree select) &&
            (select.getIdentifier().contentEquals("toLowerCase") || select.getIdentifier().contentEquals("toUpperCase")) &&
            in.isClass(in.typeOf(select.getExpression()), "java.lang.String")) {
            return select;
        }
        return null;
    }

    /**
     * {@code s.toString()} and {@code s.substring(0)} are {@code s}, {@code s.equals("")} is {@code s.isEmpty()}, and
     * {@code s.indexOf("c")} is {@code s.indexOf('c')}, for a string {@code s}.
     */
    private void checkStringCall(MethodInvocationTree tree) {
        if (!in.on(Inspection.REDUNDANT_STRING_CALL) || !(tree.getMethodSelect() instanceof MemberSelectTree select)) {
            return;
        }
        var receiver = select.getExpression();
        if (!in.isClass(in.typeOf(receiver), "java.lang.String") || in.text(receiver).equals("super")) {
            return;
        }
        var name = select.getIdentifier().toString();
        var arguments = tree.getArguments();
        var argument = arguments.isEmpty() ? null : strip(arguments.getFirst());
        String replacement;
        String title;
        var start = in.start(tree);
        var end = in.end(tree);
        if (name.equals("toString") && arguments.isEmpty()) {
            replacement = in.text(receiver);
            title = "Remove toString()";
        } else if (name.equals("substring") && (arguments.size() == 1) && Inspector.isZero(argument)) {
            replacement = in.text(receiver);
            title = "Remove substring(0)";
        } else if (name.equals("equals") && (arguments.size() == 1) && "".equals(stringValue(argument))) {
            replacement = in.text(receiver) + ".isEmpty()";
            title = "Replace with isEmpty()";
        } else if ((name.equals("indexOf") || name.equals("lastIndexOf")) && !arguments.isEmpty() && isOneCharacter(argument)) {
            var inner = in.text(argument);
            inner = inner.substring(1, inner.length() - 1);
            replacement = "'" + (inner.equals("'") ? "\\'" : inner) + "'";
            title = "Replace with " + replacement;
            start = in.start(argument);
            end = in.end(argument);
        } else {
            return;
        }
        var fix = fix(title, in.edit(start, end, replacement));
        in.report(Inspection.REDUNDANT_STRING_CALL, in.start(tree), in.end(tree), "The call on a string can be simpler", List.of(fix));
    }

    private static String stringValue(ExpressionTree tree) {
        return ((tree instanceof LiteralTree literal) && (literal.getValue() instanceof String value)) ? value : null;
    }

    private boolean isOneCharacter(ExpressionTree tree) {
        var value = stringValue(tree);
        return (value != null) && (value.length() == 1) && in.text(tree).startsWith("\"") && !in.text(tree).startsWith("\"\"\"");
    }

    /**
     * {@code new String(s)} is {@code s}.
     */
    void checkNewString(NewClassTree tree) {
        if (!in.on(Inspection.REDUNDANT_STRING_CALL) ||
            (tree.getArguments().size() != 1) ||
            (tree.getClassBody() != null) ||
            !in.isClass(in.typeOf(tree), "java.lang.String") ||
            !in.isClass(in.typeOf(tree.getArguments().getFirst()), "java.lang.String")) {
            return;
        }
        var replacement = in.receiver(tree.getArguments().getFirst());
        var fix = fix("Replace with " + shortened(replacement), in.edit(in.start(tree), in.end(tree), replacement));
        var message = "new String(s) is a copy of s, which is no different";
        in.report(Inspection.REDUNDANT_STRING_CALL, in.start(tree), in.end(tree), message, List.of(fix));
    }

    /**
     * {@code list.stream().forEach(f)} is {@code list.forEach(f)}.
     */
    private void checkStreamForEach(MethodInvocationTree tree) {
        if (!in.on(Inspection.STREAM_FOR_EACH) ||
            !(tree.getMethodSelect() instanceof MemberSelectTree select) ||
            !select.getIdentifier().contentEquals("forEach") ||
            !(strip(select.getExpression()) instanceof MethodInvocationTree stream) ||
            !stream.getArguments().isEmpty() ||
            !(stream.getMethodSelect() instanceof MemberSelectTree streamSelect) ||
            !streamSelect.getIdentifier().contentEquals("stream") ||
            !in.isSubtype(in.typeOf(streamSelect.getExpression()), "java.util.Collection")) {
            return;
        }
        var fix = fix("Remove stream()", in.edit(in.end(streamSelect.getExpression()), in.end(stream), ""));
        in.report(Inspection.STREAM_FOR_EACH, in.start(stream), in.end(stream), "A collection has forEach() itself", List.of(fix));
    }

    /**
     * {@code list.toArray(new String[list.size()])} is {@code list.toArray(new String[0])}.
     */
    private void checkSizedArray(MethodInvocationTree tree) {
        if (!in.on(Inspection.TO_ARRAY_SIZED) ||
            !(tree.getMethodSelect() instanceof MemberSelectTree select) ||
            !select.getIdentifier().contentEquals("toArray") ||
            (tree.getArguments().size() != 1) ||
            !(strip(tree.getArguments().getFirst()) instanceof NewArrayTree array) ||
            (array.getDimensions().size() != 1) ||
            !(strip(array.getDimensions().getFirst()) instanceof MethodInvocationTree size) ||
            !size.getArguments().isEmpty() ||
            !(size.getMethodSelect() instanceof MemberSelectTree sizeSelect) ||
            !sizeSelect.getIdentifier().contentEquals("size") ||
            !in.text(strip(sizeSelect.getExpression())).equals(in.text(strip(select.getExpression()))) ||
            !in.isSubtype(in.typeOf(select.getExpression()), "java.util.Collection")) {
            return;
        }
        var dimension = array.getDimensions().getFirst();
        var fix = fix("Pass an empty array", in.edit(in.start(dimension), in.end(dimension), "0"));
        var message = "An array sized to the collection is no faster than an empty one";
        in.report(Inspection.TO_ARRAY_SIZED, in.start(dimension), in.end(dimension), message, List.of(fix));
    }

    /**
     * {@code s -> s.length()} is {@code String::length}, {@code x -> System.out.println(x)} is
     * {@code System.out::println}, {@code x -> new Shop(x)} is {@code Shop::new}.
     */
    void checkMethodReference(LambdaExpressionTree tree) {
        if (!in.on(Inspection.LAMBDA_TO_METHOD_REFERENCE)) {
            return;
        }
        var body = lambdaBody(tree);
        if (body == null) {
            return;
        }
        var parameters = new ArrayList<String>();
        for (var parameter : tree.getParameters()) {
            parameters.add(parameter.getName().toString());
        }
        var edits = new ArrayList<Edit>();
        String reference = switch (strip(body)) {
            case NewClassTree created -> constructorReference(created, parameters);
            case MethodInvocationTree call -> methodReference(call, parameters, edits);
            default -> null;
        };
        if (reference == null) {
            return;
        }
        edits.add(in.edit(in.start(tree), in.end(tree), reference));
        var fix = new Fix("Replace with " + reference, edits);
        var message = "The lambda can be a method reference";
        in.report(Inspection.LAMBDA_TO_METHOD_REFERENCE, in.start(tree), in.end(tree), message, List.of(fix));
    }

    /**
     * The one expression a lambda's body is or holds, or null.
     */
    private static ExpressionTree lambdaBody(LambdaExpressionTree tree) {
        if (tree.getBody() instanceof ExpressionTree expression) {
            return expression;
        }
        if ((tree.getBody() instanceof BlockTree block) && (block.getStatements().size() == 1)) {
            return switch (block.getStatements().getFirst()) {
                case ReturnTree returned -> returned.getExpression();
                case ExpressionStatementTree statement -> statement.getExpression();
                default -> null;
            };
        }
        return null;
    }

    private String constructorReference(NewClassTree created, List<String> parameters) {
        if ((created.getClassBody() != null) || (created.getEnclosingExpression() != null) || !created.getTypeArguments().isEmpty()) {
            return null;
        }
        if (!passes(created.getArguments(), parameters, 0) || (created.getArguments().size() != parameters.size())) {
            return null;
        }
        if (in.elementOf(created) instanceof ExecutableElement constructor && constructor.isVarArgs()) {
            return null;
        }
        var type = created.getIdentifier();
        if ((type instanceof ParameterizedTypeTree generic) && generic.getTypeArguments().isEmpty()) {
            return in.text(generic.getType()) + "::new";
        }
        return in.text(type) + "::new";
    }

    private String methodReference(MethodInvocationTree call, List<String> parameters, List<Edit> edits) {
        if (!call.getTypeArguments().isEmpty() ||
            !(in.elementOf(call) instanceof ExecutableElement method) ||
            method.isVarArgs() ||
            !(method.getEnclosingElement() instanceof TypeElement owner)) {
            return null;
        }
        var arguments = call.getArguments();
        var name = method.getSimpleName().toString();
        var isStatic = method.getModifiers().contains(Modifier.STATIC);
        switch (call.getMethodSelect()) {
            case IdentifierTree _ -> {
                if ((arguments.size() != parameters.size()) || !passes(arguments, parameters, 0)) {
                    return null;
                }
                if (isStatic) {
                    var ownerName = in.nameFor(owner, edits);
                    return ((ownerName == null) || ambiguous(owner, name, arguments.size() - 1, false)) ? null : ownerName + "::" + name;
                }
                var here = in.enclosingClass();
                var inherited = (here != null) && in.context.types.isSubtype(
                    in.context.types.erasure(here.asType()),
                    in.context.types.erasure(owner.asType())
                );
                return inherited ? "this::" + name : null;
            }
            case MemberSelectTree select -> {
                var receiver = strip(select.getExpression());
                if (!parameters.isEmpty() &&
                    (receiver instanceof IdentifierTree first) &&
                    first.getName().contentEquals(parameters.getFirst()) &&
                    (arguments.size() == parameters.size() - 1) &&
                    passes(arguments, parameters, 1) &&
                    !isStatic) {
                    if (!(in.typeOf(receiver) instanceof DeclaredType declared) || ambiguous(owner, name, arguments.size() + 1, true)) {
                        return null;
                    }
                    var typeName = in.nameFor((TypeElement) declared.asElement(), edits);
                    return (typeName == null) ? null : typeName + "::" + name;
                }
                if ((arguments.size() != parameters.size()) || !passes(arguments, parameters, 0) || mentionsAny(receiver, parameters)) {
                    return null;
                }
                var target = in.elementOf(receiver);
                if (target instanceof TypeElement) {
                    return ambiguous(owner, name, arguments.size() - 1, false) ? null : in.text(receiver) + "::" + name;
                }
                if (!stable(receiver)) {
                    return null;
                }
                return in.text(receiver) + "::" + name;
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * Whether {@code arguments} are the lambda's parameters from {@code from} on, in order.
     */
    private static boolean passes(List<? extends ExpressionTree> arguments, List<String> parameters, int from) {
        for (var i = 0; i < arguments.size(); i++) {
            if (!(strip(arguments.get(i)) instanceof IdentifierTree argument) ||
                !argument.getName().contentEquals(parameters.get(from + i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether {@code owner} has a method {@code name} taking {@code arity} arguments that is static or not, as
     * {@code isStatic} says, which would make the reference mean either.
     */
    private static boolean ambiguous(TypeElement owner, String name, int arity, boolean isStatic) {
        for (var other : ElementFilter.methodsIn(owner.getEnclosedElements())) {
            if (other.getSimpleName().contentEquals(name) &&
                (other.getParameters().size() == arity) &&
                (other.getModifiers().contains(Modifier.STATIC) == isStatic)) {
                return true;
            }
        }
        return false;
    }

    private static boolean mentionsAny(ExpressionTree tree, List<String> names) {
        return switch (tree) {
            case IdentifierTree identifier -> names.contains(identifier.getName().toString());
            case MemberSelectTree select -> mentionsAny(strip(select.getExpression()), names);
            default -> true;
        };
    }

    /**
     * Whether a method reference's receiver is the same object each time the lambda would run: {@code this}, a local
     * variable or parameter, or a static field ({@code System.out}).
     */
    private boolean stable(ExpressionTree receiver) {
        var element = in.elementOf(receiver);
        if (receiver instanceof IdentifierTree identifier) {
            if (identifier.getName().contentEquals("this") || identifier.getName().contentEquals("super")) {
                return true;
            }
            return (element != null) &&
                ((element.getKind() == ElementKind.LOCAL_VARIABLE) || (element.getKind() == ElementKind.PARAMETER));
        }
        if ((receiver instanceof MemberSelectTree select) && (element instanceof VariableElement field)) {
            var qualifier = in.elementOf(strip(select.getExpression()));
            return field.getModifiers().contains(Modifier.STATIC) &&
                ((qualifier instanceof TypeElement) || (qualifier instanceof PackageElement));
        }
        return false;
    }
}
