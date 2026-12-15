package decaf4j.analysis;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;

/**
 * Change Signature (Ctrl+F6), as IntelliJ IDEA's: changes a method's name, return type and parameters (adding,
 * removing, reordering, renaming them, changing their types) together with the methods overriding it and those it
 * overrides, and changes every call to match: an argument moves with its parameter, one for a removed parameter goes,
 * and a new parameter's calls pass the value the user gives. A renamed parameter is renamed in the body and its
 * {@code @param}. A constructor's parameters can change too, with its {@code new}, {@code this(…)} and
 * {@code super(…)} calls. Method references to it are left as they are: their conflicts say where.
 */
public final class ChangeSignature {

    /**
     * A parameter as it is written: its type and its name.
     */
    public value record Parameter(String type, String name) {
    }

    /**
     * A method's signature as it is: whether it is a constructor, its name, its return type as written (empty for a
     * constructor), its parameters, and how many methods change with it (itself, and those overriding it or that it
     * overrides).
     */
    public value record Current(boolean constructor, String name, String returnType, List<Parameter> parameters, int methods) {

        public Current {
            parameters = List.copyOf(parameters);
        }
    }

    /**
     * A parameter of the new signature: the old parameter it was (its index, -1 for a new one), its type and name, and
     * for a new one what the calls pass for it.
     */
    public value record NewParameter(int oldIndex, String type, String name, String defaultValue) {
    }

    /**
     * The new signature: its name, its return type (ignored for a constructor) and its parameters in order.
     */
    public value record Spec(String name, String returnType, List<NewParameter> parameters) {

        public Spec {
            parameters = List.copyOf(parameters);
        }
    }

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final List<Path> javaFiles;
    private final BooleanSupplier cancelled;

    ChangeSignature(JavaAnalyzer analyzer,
                    Path file,
                    String text,
                    Map<Path, String> unsaved,
                    List<Path> javaFiles,
                    BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.javaFiles = javaFiles;
        this.cancelled = cancelled;
    }

    /**
     * The method and the analysis it was found in, with every file that names it.
     */
    private value record Found(JavaAnalyzer.Batch batch, ExecutableElement method, Set<ExecutableElement> family) {
    }

    /**
     * The signature as it is, with how many methods change with it, read from every file that names the method, as
     * the method may be declared in another file than the one it is named in, and overridden in others still.
     */
    Current current(Pos pos) throws IOException {
        var found = find(pos);
        var method = found.method();
        var tree = (MethodTree) found.batch().context.trees.getPath(method).getLeaf();
        var unit = found.batch().context.trees.getPath(method).getCompilationUnit();
        var source = found.batch().text(unit);
        var parameters = new ArrayList<Parameter>();
        for (var parameter : tree.getParameters()) {
            parameters.add(new Parameter(textOf(found.batch(), source, parameter.getType()), parameter.getName().toString()));
        }
        var constructor = method.getKind() == ElementKind.CONSTRUCTOR;
        var returnType = constructor ? "" : textOf(found.batch(), source, tree.getReturnType());
        var name = constructor ? method.getEnclosingElement().getSimpleName().toString() : method.getSimpleName().toString();
        return new Current(constructor, name, returnType, parameters, found.family().size());
    }

    Refactoring change(Pos pos, Spec spec) throws IOException {
        return change(pos, spec, "Change signature of ", (_, _) -> { });
    }

    /**
     * Changes the signature as {@code spec} says, letting {@code more} make further edits to the method's own file
     * (given its tree and edits) in the same refactoring, as Extract Parameter does; {@code titled} starts the title.
     */
    Refactoring change(Pos pos, Spec spec, String titled, BiConsumer<CompilationUnitTree, TextEdits> more) throws IOException {
        var found = find(pos);
        var batch = found.batch();
        var method = found.method();
        var constructor = method.getKind() == ElementKind.CONSTRUCTOR;
        var oldName = constructor ? method.getEnclosingElement().getSimpleName().toString() : method.getSimpleName().toString();
        check(spec, method, constructor);
        var renamed = !constructor && !spec.name().equals(oldName);
        var edits = new LinkedHashMap<CompilationUnitTree, TextEdits>();
        for (var member : found.family()) {
            var path = batch.context.trees.getPath(member);
            var unit = path.getCompilationUnit();
            var source = batch.text(unit);
            var unitEdits = edits.computeIfAbsent(unit, _ -> new TextEdits(source));
            declaration(batch, unit, path, member, spec, constructor, renamed, unitEdits);
            if (member.equals(method)) {
                more.accept(unit, unitEdits);
            }
        }
        for (var unit : batch.units) {
            var source = batch.text(unit);
            Supplier<TextEdits> unitEdits = () -> edits.computeIfAbsent(unit, _ -> new TextEdits(source));
            calls(batch, unit, found.family(), method, spec, oldName, renamed, unitEdits);
            if (renamed) {
                renameReferences(batch, unit, found.family(), oldName, spec.name(), unitEdits);
            }
        }
        var changes = new ArrayList<Refactoring.FileChange>();
        for (var entry : edits.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                changes.add(entry.getValue().change(batch.path(entry.getKey()), null));
            }
        }
        var title = titled + oldName;
        var refactoring = new Refactoring(title, changes, List.of());
        var newName = spec.name();
        var conflicts = Refactorings.newErrors(analyzer, batch, unsaved, changes, message -> message.replace(newName, oldName), cancelled);
        return refactoring.withConflicts(conflicts);
    }

    /**
     * Extract Parameter (Ctrl+Alt+P): the expression selected, or at {@code start} with no selection, becomes a new last
     * parameter of the method it is in, named {@code name}, which every call passes the expression for. The expression
     * may not use the method's own locals or parameters, which the callers do not have.
     */
    Refactoring extractParameter(Pos start, Pos end, String name) throws IOException {
        if (!isName(name)) {
            throw new IllegalArgumentException("“" + name + "” is not a Java name");
        }
        var alone = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var unit = alone.unit(file);
        var lines = alone.context.lines(unit);
        var expression = Extract.expressionAt(alone, unit, lines.offset(start), lines.offset(end));
        var type = alone.context.trees.getTypeMirror(expression);
        if (Snippets.isVoidOrError(type) || (type.getKind() == TypeKind.NULL)) {
            throw new IllegalArgumentException("the expression has no type a parameter can have");
        }
        TreePath methodPath = null;
        for (var at = expression; at != null; at = at.getParentPath()) {
            if (at.getLeaf() instanceof MethodTree) {
                methodPath = at;
                break;
            }
            if (at.getLeaf() instanceof ClassTree) {
                break;
            }
        }
        if (methodPath == null) {
            throw new IllegalArgumentException("the expression is not in a method");
        }
        var methodTree = (MethodTree) methodPath.getLeaf();
        var source = alone.text(unit);
        var exprStart = (int) alone.context.positions.getStartPosition(expression.getLeaf());
        var exprEnd = (int) alone.context.positions.getEndPosition(expression.getLeaf());
        for (var use : alone.context.names(unit)) {
            if ((use.start() >= exprStart) && (use.end() <= exprEnd) && Extract.isLocal(use.element())) {
                var declared = alone.context.trees.getPath(use.element());
                if ((declared != null) && within(declared, methodTree)) {
                    var used = JavaAnalyzer.describe(use.element());
                    throw new IllegalArgumentException("the expression uses " + used + ", which the method's callers do not have");
                }
            }
        }
        var method = (ExecutableElement) alone.context.trees.getElement(methodPath);
        var methodName = nameOf(method);
        var namePos = lines.pos(alone.context.nameStart(unit, methodTree, methodName));
        var current = current(namePos);
        var parameters = new ArrayList<NewParameter>();
        for (var i = 0; i < current.parameters().size(); i++) {
            var parameter = current.parameters().get(i);
            parameters.add(new NewParameter(i, parameter.type(), parameter.name(), null));
        }
        var names = new Snippets.TypeNames(unit);
        var typeText = names.of(type);
        var code = source.substring(exprStart, exprEnd);
        parameters.add(new NewParameter(-1, typeText, name, code));
        var spec = new Spec(current.name(), current.returnType(), parameters);
        return change(namePos, spec, "Extract parameter " + name + " of ", (_, edits) -> {
            edits.replace(exprStart, exprEnd, name);
            names.addImports(edits);
        });
    }

    /**
     * The name a method's declaration and calls use: its own, or its class's for a constructor.
     */
    private static String nameOf(ExecutableElement method) {
        if (method.getKind() == ElementKind.CONSTRUCTOR) {
            return method.getEnclosingElement().getSimpleName().toString();
        }
        return method.getSimpleName().toString();
    }

    private static boolean within(TreePath path, Tree ancestor) {
        for (var at = path; at != null; at = at.getParentPath()) {
            if (at.getLeaf() == ancestor) {
                return true;
            }
        }
        return false;
    }

    /**
     * The method named at {@code pos}, by its declaration or a call, with the methods that change with it, analysed
     * with every file of the project that names it (only its own file, for a private one).
     */
    private Found find(Pos pos) throws IOException {
        var alone = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var method = methodAt(alone, pos);
        var batch = alone;
        if (!method.getModifiers().contains(Modifier.PRIVATE)) {
            var name = nameOf(method);
            var naming = JavaAnalyzer.filesNaming(file, text, name, unsaved, javaFiles, cancelled);
            batch = analyzer.analyseTogether(naming, unsaved, Set.of(), cancelled);
            method = methodAt(batch, pos);
        }
        var family = new LinkedHashSet<ExecutableElement>();
        if (method.getKind() == ElementKind.CONSTRUCTOR) {
            family.add(method);
        } else {
            for (var member : Rename.family(batch, method)) {
                if (member instanceof ExecutableElement executable) {
                    family.add(executable);
                }
            }
        }
        for (var member : family) {
            if (batch.context.trees.getPath(member) == null) {
                throw new IllegalArgumentException(JavaAnalyzer.describe(member) + " is not written in the project's sources");
            }
        }
        return new Found(batch, method, family);
    }

    private ExecutableElement methodAt(JavaAnalyzer.Batch batch, Pos pos) {
        var unit = batch.unit(file);
        var offset = batch.context.lines(unit).offset(pos);
        var element = batch.context.elementAt(unit, offset);
        if (element instanceof TypeElement type) {
            // On a constructor call's class: the constructor called, when there is one in the source.
            for (var use : batch.context.names(unit)) {
                if ((use.start() <= offset) && (offset <= use.end()) && (use.constructor() instanceof ExecutableElement constructor)) {
                    element = constructor;
                }
            }
            if (element == type) {
                throw new IllegalArgumentException("put the caret on a method or constructor");
            }
        }
        if (!(element instanceof ExecutableElement method)) {
            throw new IllegalArgumentException("put the caret on a method or constructor");
        }
        if (!Rename.inProject(batch, method)) {
            throw new IllegalArgumentException(JavaAnalyzer.describe(method) + " is not written in the project's sources");
        }
        return method;
    }

    private static void check(Spec spec, ExecutableElement method, boolean constructor) {
        if (!constructor && !isName(spec.name())) {
            throw new IllegalArgumentException("“" + spec.name() + "” is not a Java name");
        }
        if (!constructor && spec.returnType().isBlank()) {
            throw new IllegalArgumentException("the method needs a return type");
        }
        var names = new HashSet<String>();
        var olds = new HashSet<Integer>();
        for (var parameter : spec.parameters()) {
            if (!isName(parameter.name())) {
                throw new IllegalArgumentException("“" + parameter.name() + "” is not a Java name");
            }
            if (!names.add(parameter.name())) {
                throw new IllegalArgumentException("two parameters are named " + parameter.name());
            }
            if (parameter.type().isBlank()) {
                throw new IllegalArgumentException("parameter " + parameter.name() + " needs a type");
            }
            if (parameter.oldIndex() >= method.getParameters().size()) {
                throw new IllegalArgumentException("parameter " + parameter.name() + " was not one of the method's");
            }
            if ((parameter.oldIndex() >= 0) && !olds.add(parameter.oldIndex())) {
                throw new IllegalArgumentException("a parameter is there twice");
            }
            if ((parameter.oldIndex() < 0) && ((parameter.defaultValue() == null) || parameter.defaultValue().isBlank())) {
                throw new IllegalArgumentException("new parameter " + parameter.name() + " needs a value for the calls to pass");
            }
        }
    }

    private static boolean isName(String name) {
        return SourceVersion.isIdentifier(name) && !SourceVersion.isKeyword(name);
    }

    /**
     * Rewrites a declaration: its name, its return type, its parameter list, and its renamed parameters' uses.
     */
    private static void declaration(JavaAnalyzer.Batch batch,
                                    CompilationUnitTree unit,
                                    TreePath path,
                                    ExecutableElement member,
                                    Spec spec,
                                    boolean constructor,
                                    boolean renamed,
                                    TextEdits edits) {
        var context = batch.context;
        var source = batch.text(unit);
        var tree = (MethodTree) path.getLeaf();
        var oldName = constructor ? member.getEnclosingElement().getSimpleName().toString() : member.getSimpleName().toString();
        var nameStart = context.nameStart(unit, tree, oldName);
        if (renamed) {
            edits.replace(nameStart, nameStart + oldName.length(), spec.name());
        }
        if (!constructor && (tree.getReturnType() != null)) {
            var start = (int) context.positions.getStartPosition(tree.getReturnType());
            var end = (int) context.positions.getEndPosition(tree.getReturnType());
            if (!source.substring(start, end).equals(spec.returnType().strip())) {
                edits.replace(start, end, spec.returnType().strip());
            }
        }
        var parameters = tree.getParameters();
        var written = new ArrayList<String>();
        var renamedParameters = new LinkedHashMap<Element, String>();
        for (var parameter : spec.parameters()) {
            if (parameter.oldIndex() < 0) {
                written.add(parameter.type().strip() + " " + parameter.name());
                continue;
            }
            var old = parameters.get(parameter.oldIndex());
            var oldType = textOf(batch, source, old.getType());
            var oldText = textOf(batch, source, old);
            if (oldType.equals(parameter.type().strip()) && old.getName().contentEquals(parameter.name())) {
                written.add(oldText);
                continue;
            }
            var modifiers = textOf(batch, source, old.getModifiers()).strip();
            written.add((modifiers.isEmpty() ? "" : modifiers + " ") + parameter.type().strip() + " " + parameter.name());
            if (!old.getName().contentEquals(parameter.name())) {
                renamedParameters.put(member.getParameters().get(parameter.oldIndex()), parameter.name());
            }
        }
        var open = source.indexOf('(', nameStart + oldName.length());
        int listStart;
        int listEnd;
        if (parameters.isEmpty()) {
            listStart = open + 1;
            listEnd = open + 1;
        } else {
            listStart = (int) context.positions.getStartPosition(parameters.getFirst());
            listEnd = (int) context.positions.getEndPosition(parameters.getLast());
        }
        var list = String.join(", ", written);
        if (!source.substring(listStart, listEnd).equals(list)) {
            edits.replace(listStart, listEnd, list);
        }
        renamedParameters.forEach((parameter, newName) -> {
            var oldParameterName = parameter.getSimpleName().toString();
            Rename.occurrences(batch, unit, Set.of(parameter), oldParameterName).forEach((start, end) -> {
                if ((start < listStart) || (start >= listEnd)) {
                    edits.replace(start, end, newName);
                }
            });
        });
    }

    /**
     * Rewrites the calls of the family in a file: the method's name and the arguments.
     */
    private static void calls(JavaAnalyzer.Batch batch,
                              CompilationUnitTree unit,
                              Set<ExecutableElement> family,
                              ExecutableElement method,
                              Spec spec,
                              String oldName,
                              boolean renamed,
                              Supplier<TextEdits> editsFor) {
        var context = batch.context;
        var source = batch.text(unit);
        var unchanged = unchangedArguments(spec, method);
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                var element = context.trees.getElement(getCurrentPath());
                if (family.contains(element)) {
                    var select = call.getMethodSelect();
                    var open = source.indexOf('(', (int) context.positions.getEndPosition(select));
                    arguments(call.getArguments(), open, (ExecutableElement) element);
                }
                return super.visitMethodInvocation(call, unused);
            }

            @Override
            public Void visitNewClass(NewClassTree created, Void unused) {
                var element = context.trees.getElement(getCurrentPath());
                if (family.contains(element)) {
                    var open = source.indexOf('(', (int) context.positions.getEndPosition(created.getIdentifier()));
                    arguments(created.getArguments(), open, (ExecutableElement) element);
                }
                return super.visitNewClass(created, unused);
            }

            private void arguments(List<? extends ExpressionTree> arguments, int open, ExecutableElement called) {
                if (unchanged) {
                    return;
                }
                var old = new ArrayList<String>();
                var count = called.getParameters().size();
                for (var i = 0; i < arguments.size(); i++) {
                    var argument = textOf(batch, source, arguments.get(i));
                    if (called.isVarArgs() && (i >= count)) {
                        old.set(count - 1, old.get(count - 1) + ", " + argument);
                    } else {
                        old.add(argument);
                    }
                }
                var written = new ArrayList<String>();
                for (var parameter : spec.parameters()) {
                    if (parameter.oldIndex() < 0) {
                        written.add(parameter.defaultValue().strip());
                    } else if (parameter.oldIndex() < old.size()) {
                        written.add(old.get(parameter.oldIndex()));
                    }
                }
                int start;
                int end;
                if (arguments.isEmpty()) {
                    start = open + 1;
                    end = open + 1;
                } else {
                    start = (int) context.positions.getStartPosition(arguments.getFirst());
                    end = (int) context.positions.getEndPosition(arguments.getLast());
                }
                editsFor.get().replace(start, end, String.join(", ", written));
            }
        }.scan(unit, null);
    }

    /**
     * Whether the calls' arguments stay as they are: the same parameters in the same order, none added.
     */
    private static boolean unchangedArguments(Spec spec, ExecutableElement method) {
        if (spec.parameters().size() != method.getParameters().size()) {
            return false;
        }
        for (var i = 0; i < spec.parameters().size(); i++) {
            if (spec.parameters().get(i).oldIndex() != i) {
                return false;
            }
        }
        return true;
    }

    /**
     * Renames the family's name where a file refers to it other than in a declaration: calls, method references and doc
     * comments.
     */
    private static void renameReferences(JavaAnalyzer.Batch batch,
                                         CompilationUnitTree unit,
                                         Set<ExecutableElement> family,
                                         String oldName,
                                         String newName,
                                         Supplier<TextEdits> editsFor) {
        var declared = new HashSet<Integer>();
        for (var member : family) {
            var path = batch.context.trees.getPath(member);
            if ((path != null) && (path.getCompilationUnit() == unit)) {
                declared.add(batch.context.nameStart(unit, path.getLeaf(), oldName));
            }
        }
        var found = Rename.occurrences(batch, unit, new HashSet<>(family), oldName);
        found.forEach((start, end) -> {
            if (!declared.contains(start)) {
                editsFor.get().replace(start, end, newName);
            }
        });
    }

    static String textOf(JavaAnalyzer.Batch batch, String source, Tree tree) {
        var start = (int) batch.context.positions.getStartPosition(tree);
        var end = (int) batch.context.positions.getEndPosition(tree);
        return ((start < 0) || (end < start)) ? "" : source.substring(start, end);
    }
}
