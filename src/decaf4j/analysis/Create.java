package decaf4j.analysis;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.ArrayTypeTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.ThrowTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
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
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Creates what a name javac could not resolve should be, from how it is used, as IntelliJ IDEA's Alt+Enter does: a method
 * for a call, in the class it is called on when that is the project's; a constructor for a {@code new}; a local variable,
 * a field or a constant for a name in an expression; a class, record, interface, enum, exception or annotation for a type,
 * in a new file beside this one. Parameters take the types and names of what the call passes, and what is returned the
 * type that is expected where the call is; what cannot be told is an {@code Object}.
 */
final class Create {

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final BooleanSupplier cancelled;

    private JavaAnalyzer.Batch batch;
    private JavaAnalyzer.Context context;
    private CompilationUnitTree unit;
    private int offset;

    Create(JavaAnalyzer analyzer, Path file, String text, Map<Path, String> unsaved, BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.cancelled = cancelled;
    }

    /**
     * What could be created for the name at a position, the likeliest first; empty when the name is one javac knows, or
     * nothing can be made for it.
     */
    List<Generated> creations(Pos pos) throws IOException {
        analyse(Map.of(file, text));
        offset = context.lines(unit).offset(pos);
        var name = nameAt();
        if (name == null) {
            return List.of();
        }
        var parent = name.getParentPath().getLeaf();
        if ((parent instanceof MethodInvocationTree call) && (call.getMethodSelect() == name.getLeaf())) {
            return methods(name);
        }
        var made = newOf(name);
        if ((made != null) && isKnownClass(context.trees.getElement(name))) {
            return constructors(name);
        }
        if (isTypePlace(name)) {
            return types(name, made);
        }
        var found = new ArrayList<Generated>();
        if (startsUpper(name) && (parent instanceof MemberSelectTree) && !isKnownClass(context.trees.getElement(name))) {
            return types(name, null);
        }
        found.addAll(variables(name));
        return found;
    }

    private void analyse(Map<Path, String> texts) throws IOException {
        batch = analyzer.analyseTogether(texts, unsaved, Set.of(), cancelled);
        context = batch.context;
        unit = batch.unit(file);
    }

    /**
     * The identifier, or the member access, whose name is at the offset.
     */
    private TreePath nameAt() {
        var found = new TreePath[1];
        var source = batch.text(unit);
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitImport(ImportTree tree, Void unused) {
                return null;
            }

            @Override
            public Void visitIdentifier(IdentifierTree tree, Void unused) {
                if ((start(tree) <= offset) && (offset <= end(tree))) {
                    found[0] = getCurrentPath();
                }
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
                super.visitMemberSelect(tree, unused);
                var end = end(tree);
                var start = end - tree.getIdentifier().length();
                if ((start <= offset) && (offset <= end) && source.startsWith(tree.getIdentifier().toString(), Math.max(0, start))) {
                    found[0] = getCurrentPath();
                }
                return null;
            }
        }.scan(unit, null);
        return found[0];
    }

    private int start(Tree tree) {
        return (int) context.positions.getStartPosition(tree);
    }

    private int end(Tree tree) {
        return (int) context.positions.getEndPosition(tree);
    }

    private static String simpleName(TreePath name) {
        return switch (name.getLeaf()) {
            case MemberSelectTree select -> select.getIdentifier().toString();
            case IdentifierTree identifier -> identifier.getName().toString();
            default -> "";
        };
    }

    private static boolean startsUpper(TreePath name) {
        var simple = simpleName(name);
        return !simple.isEmpty() && Character.isUpperCase(simple.charAt(0)) && !isConstantName(simple);
    }

    private static boolean isConstantName(String name) {
        return (name.length() > 1) && name.equals(name.toUpperCase()) && Character.isLetter(name.charAt(0));
    }

    private static boolean isKnownClass(Element element) {
        return (element instanceof TypeElement type) && (type.asType().getKind() != TypeKind.ERROR);
    }

    /**
     * The {@code new} whose class is named, or null.
     */
    private static TreePath newOf(TreePath name) {
        var at = name;
        if (at.getParentPath().getLeaf() instanceof ParameterizedTypeTree generic && (generic.getType() == at.getLeaf())) {
            at = at.getParentPath();
        }
        var parent = at.getParentPath();
        return ((parent.getLeaf() instanceof NewClassTree made) && (made.getIdentifier() == at.getLeaf())) ? parent : null;
    }

    private static boolean isTypePlace(TreePath name) {
        var leaf = name.getLeaf();
        return switch (name.getParentPath().getLeaf()) {
            case VariableTree variable -> variable.getType() == leaf;
            case MethodTree method -> (method.getReturnType() == leaf) || method.getThrows().contains(leaf);
            case ClassTree _, ParameterizedTypeTree _, ArrayTypeTree _, AnnotationTree _ -> true;
            case NewClassTree made -> made.getIdentifier() == leaf;
            case TypeCastTree cast -> cast.getType() == leaf;
            case InstanceOfTree test -> test.getType() == leaf;
            default -> false;
        };
    }

    /**
     * The class something is created in: its tree in its file, which may be another than the one being edited.
     */
    private value record Target(TreePath path, TypeElement type, CompilationUnitTree unit, Path file, boolean isStatic, boolean own) {
    }

    /**
     * Where a member named at {@code name} goes: the class it is named on, when it is one of the project's, else the class
     * the name is in; null when it cannot be written there. Reads the file of another class together with this one, so that
     * what was read before is read again: the name is looked up anew.
     */
    private Target target(TreePath name) throws IOException {
        if (!(name.getLeaf() instanceof MemberSelectTree select)) {
            var path = Extract.enclosingClass(name);
            if ((path == null) || !(context.trees.getElement(path) instanceof TypeElement type)) {
                return null;
            }
            return new Target(path, type, unit, file, Extract.inStaticContext(batch, name), true);
        }
        var receiver = new TreePath(name, select.getExpression());
        var element = context.trees.getElement(receiver);
        var named = element instanceof TypeElement;
        var type = context.trees.getTypeMirror(receiver);
        if ((type == null) || !(context.types.asElement(type) instanceof TypeElement owner) || !isKnownClass(owner)) {
            return null;
        }
        return target(owner, named);
    }

    private Target target(TypeElement owner, boolean isStatic) throws IOException {
        if (!(context.declaration(owner) instanceof Declaration.InSource(var ownerFile, _, _))) {
            return null;
        }
        var binaryName = context.elements.getBinaryName(owner).toString();
        var other = ownerFile.toAbsolutePath().normalize();
        if (batch.unit(other) == null) {
            var content = unsaved.getOrDefault(other, JavaAnalyzer.read(other));
            if (content == null) {
                return null;
            }
            var texts = new LinkedHashMap<Path, String>();
            texts.put(file, text);
            texts.put(other, content);
            analyse(texts);
        }
        var ownerUnit = batch.unit(other);
        var type = context.typeNamed(binaryName, List.of(ownerUnit));
        var path = (type == null) ? null : context.trees.getPath(type);
        if (path == null) {
            return null;
        }
        var here = Extract.enclosingClass(nameAt());
        var own = other.equals(file) && (here != null) && outermost(here).getLeaf().equals(outermost(path).getLeaf());
        return new Target(path, type, ownerUnit, other, isStatic, own);
    }

    private static TreePath outermost(TreePath path) {
        var found = path;
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() instanceof ClassTree) {
                found = at;
            }
        }
        return found;
    }

    /**
     * How what is created in a class is reached from here: {@code private} in the class itself, nothing in its package,
     * else {@code public}; nothing in an interface.
     */
    private String access(Target target) {
        if (target.type().getKind() == ElementKind.INTERFACE) {
            return "";
        }
        if (target.own()) {
            return "private ";
        }
        var here = (unit.getPackageName() == null) ? "" : unit.getPackageName().toString();
        return context.elements.getPackageOf(target.type()).getQualifiedName().contentEquals(here) ? "" : "public ";
    }

    private List<Generated> methods(TreePath name) throws IOException {
        var target = target(name);
        if (target == null) {
            return List.of();
        }
        // The class's file may have been read with this one just now: the call is that analysis's.
        var call = nameAt().getParentPath();
        var tree = (MethodInvocationTree) call.getLeaf();
        var methodName = simpleName(nameAt());
        if (methodName.equals("this") || methodName.equals("super")) {
            return List.of();
        }
        var names = new Snippets.TypeNames(target.unit());
        var parameters = parameters(tree.getArguments(), call, target.type(), names);
        var expected = expected(call);
        var returned = MemberWriter.visibleIn(expected, target.type(), context);
        String type;
        if ((returned != null) && (returned.getKind() == TypeKind.VOID)) {
            type = "void";
        } else {
            type = MemberWriter.isKnown(returned) ? names.of(returned) : "Object";
        }
        var isInterface = target.type().getKind() == ElementKind.INTERFACE;
        var head = access(target) + (target.isStatic() ? "static " : "") + type + " " + methodName + "(" + parameters + ")";
        String member;
        if (isInterface && !target.isStatic()) {
            member = head + ";";
        } else if (type.equals("void")) {
            member = head + " {\n}";
        } else {
            var value = MemberWriter.isKnown(returned) ? MemberWriter.defaultValue(returned) : "null";
            member = head + " {\n" + Snippets.indentUnit(batch.text(target.unit())) + "return " + value + ";\n}";
        }
        return List.of(member("Create method " + quoted(methodName) + in(target), target, member, names));
    }

    private List<Generated> constructors(TreePath name) throws IOException {
        var owner = (TypeElement) context.trees.getElement(name);
        if ((owner.getKind() != ElementKind.CLASS) && (owner.getKind() != ElementKind.ENUM)) {
            return List.of();
        }
        var target = target(owner, false);
        if (target == null) {
            return List.of();
        }
        var made = newOf(nameAt());
        var names = new Snippets.TypeNames(target.unit());
        var parameters = parameters(((NewClassTree) made.getLeaf()).getArguments(), made, target.type(), names);
        var member = access(target).replace("private ", "") + target.type().getSimpleName() + "(" + parameters + ") {\n}";
        return List.of(member("Create constructor in " + quoted(target.type().getSimpleName()), target, member, names));
    }

    private static String quoted(CharSequence name) {
        return "'" + name + "'";
    }

    private static String in(Target target) {
        return target.own() ? "" : " in " + quoted(target.type().getSimpleName());
    }

    private Generated member(String title, Target target, String member, Snippets.TypeNames names) {
        var edits = new TextEdits(batch.text(target.unit()));
        var near = (target.file().equals(file) && target.own()) ? offset : Integer.MAX_VALUE;
        new MemberWriter(batch, target.unit()).insert(target.path(), near, List.of(member), edits);
        names.addImports(edits);
        var change = edits.change(target.file(), null);
        return new Generated(new Refactoring(title, List.of(change), List.of()), target.file(), Generate.caretIn(change, member));
    }

    /**
     * Parameters for what a call passes, each named after it.
     */
    private String parameters(List<? extends ExpressionTree> arguments, TreePath call, TypeElement target, Snippets.TypeNames names) {
        var written = new ArrayList<String>();
        var taken = new HashSet<String>();
        for (var argument : arguments) {
            var path = new TreePath(call, argument);
            var type = MemberWriter.visibleIn(context.trees.getTypeMirror(path), target, context);
            var known = MemberWriter.isKnown(type);
            var name = Snippets.suggestName(path, known ? type : null, taken);
            taken.add(name);
            written.add((known ? names.of(type) : "Object") + " " + name);
        }
        return String.join(", ", written);
    }

    private List<Generated> variables(TreePath name) throws IOException {
        var simple = simpleName(name);
        var found = new ArrayList<Generated>();
        var isLocal = name.getLeaf() instanceof IdentifierTree;
        if (isLocal && !isConstantName(simple)) {
            var local = local(name, simple);
            if (local != null) {
                found.add(local);
            }
        }
        var target = target(name);
        if (target == null) {
            return found;
        }
        // Looked up again: the class's file may have been read with this one just now.
        var expected = MemberWriter.visibleIn(expected(nameAt()), target.type(), context);
        var known = MemberWriter.isKnown(expected);
        var isConstant = isConstantName(simple) && (isLocal || target.isStatic());
        var isInterface = target.type().getKind() == ElementKind.INTERFACE;
        if ((target.type().getKind() == ElementKind.RECORD) && !isConstant && !target.isStatic()) {
            return found;
        }
        if (isInterface && !isConstant) {
            return found;
        }
        for (var constant : isConstant ? List.of(true, false) : List.of(false)) {
            if (isInterface && !constant) {
                continue;
            }
            var names = new Snippets.TypeNames(target.unit());
            var type = known ? names.of(expected) : "Object";
            var statically = (constant || target.isStatic()) && !isInterface;
            var value = known ? MemberWriter.defaultValue(expected) : "null";
            var declaration = access(target) + (statically ? "static " : "") + ((constant && !isInterface) ? "final " : "") +
                type + " " + simple + (constant ? " = " + value : "") + ";";
            var edits = new TextEdits(batch.text(target.unit()));
            try {
                Extract.insertMember(batch, target.unit(), target.path(), declaration, !constant, edits);
            } catch (IllegalArgumentException _) {
                // An enum with only constants has no place for a field yet.
                continue;
            }
            names.addImports(edits);
            var change = edits.change(target.file(), null);
            var what = constant ? "constant " : "field ";
            var refactoring = new Refactoring("Create " + what + quoted(simple) + in(target), List.of(change), List.of());
            var lines = JavaAnalyzer.Lines.of(change.after());
            var at = change.after().indexOf(declaration);
            // A constant's value is what comes next; a field is ready to be used.
            var place = constant ? at + declaration.length() - 1 - value.length() : at + declaration.length();
            found.add(new Generated(refactoring, target.file(), lines.pos(place)));
        }
        return found;
    }

    /**
     * A local variable declared before the statement a name is in, or by it when it sets the variable; null where there can
     * be none.
     */
    private Generated local(TreePath name, String simple) {
        TreePath statement;
        try {
            statement = Extract.anchor(name);
        } catch (IllegalArgumentException _) {
            return null;
        }
        var source = batch.text(unit);
        var names = new Snippets.TypeNames(unit);
        var edits = new TextEdits(source);
        var expected = expected(name);
        var known = MemberWriter.isKnown(expected);
        var type = known ? names.of(expected) : "Object";
        var at = start(statement.getLeaf());
        var sets = (statement.getLeaf() instanceof ExpressionStatementTree expression) &&
            (expression.getExpression() instanceof AssignmentTree assignment) &&
            (assignment.getVariable() == name.getLeaf());
        var caret = at + type.length() + 1 + simple.length();
        if (sets) {
            var declared = (known && (analyzer.setup().release() >= 10)) ? "var" : type;
            edits.insert(at, declared + " ");
            caret = at + declared.length() + 1 + simple.length();
        } else {
            var value = known ? MemberWriter.defaultValue(expected) : "null";
            edits.insert(at, type + " " + simple + " = " + value + ";\n" + Snippets.indentAt(source, at));
            caret += " = ".length();
        }
        var written = edits.change(file, null).after().length();
        names.addImports(edits);
        var change = edits.change(file, null);
        // Imports go above, and move it by what they add.
        var place = JavaAnalyzer.Lines.of(change.after()).pos(caret + change.after().length() - written);
        return new Generated(new Refactoring("Create local variable " + quoted(simple), List.of(change), List.of()), file, place);
    }

    /**
     * Classes, records, interfaces and enums of a name, each in a file of its own beside this one.
     */
    private List<Generated> types(TreePath name, TreePath made) {
        var simple = simpleName(name);
        if (!(name.getLeaf() instanceof IdentifierTree) || simple.isEmpty()) {
            return List.of();
        }
        var target = file.resolveSibling(simple + ".java");
        if (Files.exists(target)) {
            return List.of();
        }
        var packageName = (unit.getPackageName() == null) ? "" : unit.getPackageName().toString();
        var parent = name.getParentPath().getLeaf();
        var found = new ArrayList<Generated>();
        if (parent instanceof AnnotationTree) {
            found.add(type("annotation", target, packageName, List.of(), "public @interface " + simple + " {\n}\n"));
            return found;
        }
        if (parent instanceof ClassTree type) {
            var isClass = type.getExtendsClause() == name.getLeaf();
            var kind = isClass ? "class" : "interface";
            found.add(type(kind, target, packageName, List.of(), "public " + kind + " " + simple + " {\n}\n"));
            return found;
        }
        var thrown = (made == null) ? null : made.getParentPath().getLeaf();
        var isUnchecked = thrown instanceof ThrowTree;
        var isException = isUnchecked ||
            ((parent instanceof MethodTree method) && method.getThrows().contains(name.getLeaf())) ||
            ((parent instanceof VariableTree) && (name.getParentPath().getParentPath().getLeaf() instanceof CatchTree));
        var names = new Snippets.TypeNames(unit);
        var arguments = (made == null) ? "" : parameters(((NewClassTree) made.getLeaf()).getArguments(), made, objectType(), names);
        var indent = Snippets.indentUnit(batch.text(unit));
        var constructor = arguments.isEmpty() ? "" : indent + "public " + simple + "(" + arguments + ") {\n" + indent + "}\n";
        if (isException) {
            var superclass = isUnchecked ? "RuntimeException" : "Exception";
            var passed = arguments.startsWith("String ") && !arguments.contains(",");
            if (passed) {
                var message = arguments.substring("String ".length());
                constructor = constructor.replace("{\n", "{\n" + indent + indent + "super(" + message + ");\n");
            }
            var declaration = "public class " + simple + " extends " + superclass + " {\n" + constructor + "}\n";
            found.add(type("exception", target, packageName, imports(names, packageName), declaration));
            return found;
        }
        var supertype = (made == null) ? null : expected(made);
        var extending = "";
        if ((supertype != null) && (context.types.asElement(supertype) instanceof TypeElement element) && isKnownClass(element)) {
            var isObject = element.getQualifiedName().contentEquals("java.lang.Object");
            var isInterface = element.getKind() == ElementKind.INTERFACE;
            var open = (element.getKind() == ElementKind.CLASS) && !element.getModifiers().contains(Modifier.FINAL);
            var variables = namesVariables(supertype);
            if (!isObject && !variables && (isInterface || open)) {
                extending = (isInterface ? " implements " : " extends ") + names.of(supertype);
            }
        }
        var imports = imports(names, packageName);
        found.add(type("class", target, packageName, imports, "public class " + simple + extending + " {\n" + constructor + "}\n"));
        if ((analyzer.setup().release() >= 16) && !extending.startsWith(" extends")) {
            var declaration = "public record " + simple + "(" + arguments + ")" + extending + " {\n}\n";
            found.add(type("record", target, packageName, imports, declaration));
        }
        if (made == null) {
            found.add(type("interface", target, packageName, List.of(), "public interface " + simple + " {\n}\n"));
            found.add(type("enum", target, packageName, List.of(), "public enum " + simple + " {\n}\n"));
        }
        return found;
    }

    private static boolean namesVariables(TypeMirror type) {
        return (type.getKind() == TypeKind.DECLARED) &&
            ((DeclaredType) type).getTypeArguments().stream()
                .anyMatch(argument -> (argument.getKind() == TypeKind.TYPEVAR) || namesVariables(argument));
    }

    private TypeElement objectType() {
        return context.elements.getTypeElement("java.lang.Object");
    }

    /**
     * The imports the new file needs for the types {@code names} wrote: those this file has them by, too.
     */
    private List<String> imports(Snippets.TypeNames names, String packageName) {
        return names.used().stream()
            .filter(each -> {
                var container = each.contains(".") ? each.substring(0, each.lastIndexOf('.')) : "";
                return !container.equals("java.lang") && !container.equals(packageName);
            })
            .toList();
    }

    private static Generated type(String kind, Path target, String packageName, List<String> imports, String declaration) {
        var content = new StringBuilder();
        if (!packageName.isEmpty()) {
            content.append("package ").append(packageName).append(";\n\n");
        }
        for (var each : imports) {
            content.append("import ").append(each).append(";\n");
        }
        content.append(imports.isEmpty() ? "" : "\n").append(declaration);
        var name = target.getFileName().toString().replaceFirst("\\.java$", "");
        var change = Refactoring.FileChange.creating(target, content.toString());
        var line = (int) content.substring(0, content.indexOf(declaration)).chars().filter(c -> c == '\n').count();
        var caret = new Pos(line, declaration.indexOf('\n'));
        return new Generated(new Refactoring("Create " + kind + " " + quoted(name), List.of(change), List.of()), target, caret);
    }

    /**
     * The type an expression is expected to have where it is: that of the variable it sets, of what its method returns, of
     * the parameter it is passed for; {@code void} when nothing is done with it; null when that cannot be told.
     */
    private TypeMirror expected(TreePath path) {
        var leaf = path.getLeaf();
        var parentPath = path.getParentPath();
        if (parentPath == null) {
            return null;
        }
        return switch (parentPath.getLeaf()) {
            case ExpressionStatementTree _ -> context.types.getNoType(TypeKind.VOID);
            case ParenthesizedTree _ -> expected(parentPath);
            case ConditionalExpressionTree conditional -> (conditional.getCondition() == leaf) ? bool() : expected(parentPath);
            case VariableTree variable when variable.getInitializer() == leaf -> {
                var element = context.trees.getElement(parentPath);
                // Only a type written tells what is expected: var takes the type it gets.
                var type = variable.getType();
                var written = (type != null) && !type.toString().equals("var") && (start(type) >= 0);
                yield (written && (element != null)) ? element.asType() : null;
            }
            case AssignmentTree assignment -> {
                var other = (assignment.getVariable() == leaf) ? assignment.getExpression() : assignment.getVariable();
                yield typeOf(parentPath, other);
            }
            case CompoundAssignmentTree assignment -> {
                yield typeOf(parentPath, (assignment.getVariable() == leaf) ? assignment.getExpression() : assignment.getVariable());
            }
            case ReturnTree _ -> returned(parentPath);
            case IfTree _, WhileLoopTree _, DoWhileLoopTree _, ForLoopTree _ -> bool();
            case UnaryTree unary when unary.getKind() == Tree.Kind.LOGICAL_COMPLEMENT -> bool();
            case UnaryTree _ -> context.types.getPrimitiveType(TypeKind.INT);
            case BinaryTree binary -> switch (binary.getKind()) {
                case CONDITIONAL_AND, CONDITIONAL_OR -> bool();
                default -> typeOf(parentPath, (binary.getLeftOperand() == leaf) ? binary.getRightOperand() : binary.getLeftOperand());
            };
            case TypeCastTree cast -> typeOf(parentPath, cast.getType());
            case ThrowTree _ -> context.elements.getTypeElement("java.lang.RuntimeException").asType();
            case EnhancedForLoopTree loop when loop.getExpression() == leaf -> iterable(parentPath, loop);
            case MethodInvocationTree call when call.getArguments().contains(leaf) -> {
                yield parameter(context.trees.getElement(parentPath), call.getArguments().indexOf(leaf));
            }
            case NewClassTree made when made.getArguments().contains(leaf) -> {
                yield parameter(context.trees.getElement(parentPath), made.getArguments().indexOf(leaf));
            }
            default -> null;
        };
    }

    private TypeMirror bool() {
        return context.types.getPrimitiveType(TypeKind.BOOLEAN);
    }

    private TypeMirror typeOf(TreePath parent, Tree tree) {
        return context.trees.getTypeMirror(new TreePath(parent, tree));
    }

    /**
     * What the method around a {@code return} returns; null in a lambda, whose type is not told.
     */
    private TypeMirror returned(TreePath path) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() instanceof LambdaExpressionTree) {
                return null;
            }
            if (at.getLeaf() instanceof MethodTree) {
                return (context.trees.getElement(at) instanceof ExecutableElement method) ? method.getReturnType() : null;
            }
        }
        return null;
    }

    private TypeMirror iterable(TreePath path, EnhancedForLoopTree loop) {
        var item = context.trees.getElement(new TreePath(path, loop.getVariable()));
        var type = context.elements.getTypeElement("java.util.List");
        var isKnown = (item != null) && MemberWriter.isKnown(item.asType()) && !item.asType().getKind().isPrimitive();
        return isKnown ? context.types.getDeclaredType(type, item.asType()) : type.asType();
    }

    private static TypeMirror parameter(Element called, int index) {
        if (!(called instanceof ExecutableElement method) || (index >= method.getParameters().size())) {
            return null;
        }
        return method.getParameters().get(index).asType();
    }
}
