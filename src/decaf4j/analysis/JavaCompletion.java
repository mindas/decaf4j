package decaf4j.analysis;

import com.sun.source.tree.ArrayTypeTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ErroneousTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.Scope;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnionTypeTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import decaf4j.analysis.Completion.Kind;
import decaf4j.analysis.Completions.Place;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

/**
 * Works out what code completion offers at a place in a Java file. The name being typed there is replaced by a
 * placeholder (with a {@code ;} after it when nothing follows on its line, so javac's parser does not take the next line
 * for part of it), javac attributes the file, and the placeholder's place in the tree says what fits: after a dot, the
 * members of the type before it (its static members and nested types after a type's name, the classes and packages of
 * a package after a package's name); elsewhere, the locals in scope, the members of the enclosing classes, the classes
 * in scope (imported, of {@code java.lang}, of the file's package) and keywords; where only a type can go, classes and
 * the keywords that start a declaration. Only what the place can access is offered.
 *
 * <p>Identity class: it holds one javac task's utilities, and gathers completions as it goes.
 */
final class JavaCompletion {

    /**
     * The name put in place of what is being typed; no one writes it.
     */
    static final String PLACEHOLDER = "decaf4jCompletion";

    private static final List<String> TYPE_KEYWORDS = List.of(
        "boolean", "byte", "char", "short", "int", "long", "float", "double", "void", "var", "final"
    );

    private static final List<String> DECLARATION_KEYWORDS = List.of(
        "public", "protected", "private", "static", "abstract", "sealed", "non-sealed", "synchronized", "transient",
        "volatile", "default", "class", "interface", "enum", "record", "value"
    );

    private static final List<String> STATEMENT_KEYWORDS = List.of(
        "this", "super", "null", "true", "false", "new", "return", "if", "else", "for", "while", "do", "switch", "case",
        "break", "continue", "try", "catch", "finally", "throw", "instanceof", "yield", "assert", "class"
    );

    /**
     * A parameter name a class file did not keep ({@code arg0}), left out of a method's label.
     */
    static final Pattern UNNAMED = Pattern.compile("arg\\d+");

    /**
     * The text javac is given, with the placeholder in place of the name at the caret, and where that name starts.
     */
    value record Prepared(String text, int start) {
    }

    /**
     * What kind of place the caret is at, and what fits there.
     */
    value record Found(Place place, List<Completion> items) {
    }

    /**
     * What kind of place it is, worked out as the completions are.
     */
    private Place place = Place.OTHER;

    private final Trees trees;
    private final Elements elements;
    private final Types types;
    private final List<Path> sourceRoots;

    /**
     * What has been found, by kind and label, so a name shadowed further out is offered once, as the nearer one.
     */
    private final Map<String, Completion> found = new LinkedHashMap<>();

    JavaCompletion(JavacTask task, List<Path> sourceRoots) {
        trees = Trees.instance(task);
        elements = task.getElements();
        types = task.getTypes();
        this.sourceRoots = sourceRoots;
    }

    /**
     * Puts the placeholder in place of the name around {@code offset} (from its start to its end, as a caret may be in
     * the middle of a name).
     */
    static Prepared prepare(String text, int offset) {
        var start = Math.min(offset, text.length());
        while ((start > 0) && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        var end = Math.min(offset, text.length());
        while ((end < text.length()) && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        var lineEnd = text.indexOf('\n', end);
        var rest = text.substring(end, (lineEnd < 0) ? text.length() : lineEnd);
        var tail = rest.isBlank() ? ";" : "";
        return new Prepared(text.substring(0, start) + PLACEHOLDER + tail + text.substring(end), start);
    }

    /**
     * What fits where the placeholder is in a file javac has attributed; nothing when it is not in code (in a comment
     * or a string).
     */
    Found complete(CompilationUnitTree unit) {
        var path = placeholder(unit);
        if (path == null) {
            return new Found(Place.OTHER, List.of());
        }
        switch (path.getLeaf()) {
            case MemberSelectTree select -> {
                var importing = path.getParentPath().getLeaf() instanceof ImportTree;
                place = importing ? Place.OTHER : Place.MEMBER;
                afterDot(path, new TreePath(path, select.getExpression()), importing);
            }
            case MemberReferenceTree reference -> {
                place = Place.MEMBER;
                methodReference(path, new TreePath(path, reference.getQualifierExpression()));
            }
            case IdentifierTree identifier -> plain(unit, path, identifier);
            default -> {
            }
        }
        return new Found(place, List.copyOf(found.values()));
    }

    /**
     * The placeholder's path, looking into the trees javac's parser kept as erroneous too.
     */
    private static TreePath placeholder(CompilationUnitTree unit) {
        var at = new TreePath[1];
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitErroneous(ErroneousTree tree, Void unused) {
                for (var error : tree.getErrorTrees()) {
                    scan(new TreePath(getCurrentPath(), error), null);
                }
                return null;
            }

            @Override
            public Void visitIdentifier(IdentifierTree tree, Void unused) {
                if (tree.getName().contentEquals(PLACEHOLDER)) {
                    at[0] = getCurrentPath();
                }
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
                if (tree.getIdentifier().contentEquals(PLACEHOLDER)) {
                    at[0] = getCurrentPath();
                }
                return super.visitMemberSelect(tree, unused);
            }

            @Override
            public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
                if (tree.getName().contentEquals(PLACEHOLDER)) {
                    at[0] = getCurrentPath();
                }
                return super.visitMemberReference(tree, unused);
            }
        }.scan(unit, null);
        return at[0];
    }

    /**
     * After a dot: what the expression before it has, by what it is.
     */
    private void afterDot(TreePath path, TreePath expression, boolean importing) {
        var scope = trees.getScope(path);
        var element = trees.getElement(expression);
        switch (element) {
            case PackageElement pack -> packageMembers(scope, pack);
            case TypeElement type when importing -> {
                var importTree = (ImportTree) path.getParentPath().getLeaf();
                members(scope, (DeclaredType) type.asType(), true, false, !importTree.isStatic(), 0, importTree.isStatic());
            }
            case TypeElement type -> {
                members(scope, (DeclaredType) type.asType(), true, false, true, 0, false);
                keyword("class", 5);
            }
            case null, default -> instanceMembers(scope, trees.getTypeMirror(expression), false);
        }
    }

    private void methodReference(TreePath path, TreePath expression) {
        var scope = trees.getScope(path);
        if (trees.getElement(expression) instanceof TypeElement type) {
            // Type::method takes its static methods, and its instance methods with the receiver as first argument.
            members(scope, (DeclaredType) type.asType(), true, true, false, 0, true);
            keyword("new", 5);
        } else {
            instanceMembers(scope, trees.getTypeMirror(expression), true);
        }
    }

    private void instanceMembers(Scope scope, TypeMirror type, boolean namesOnly) {
        switch (type) {
            case DeclaredType declared -> members(scope, declared, false, true, false, 0, namesOnly);
            case TypeVariable variable -> instanceMembers(scope, variable.getUpperBound(), namesOnly);
            case IntersectionType intersection -> {
                for (var bound : intersection.getBounds()) {
                    instanceMembers(scope, bound, namesOnly);
                }
            }
            case ArrayType _ -> {
                add(new Completion("length", "length", "int", Kind.FIELD, "length", 6, 0, null));
                var object = elements.getTypeElement("java.lang.Object");
                if (object != null) {
                    members(scope, (DeclaredType) object.asType(), false, true, false, 1, namesOnly);
                }
            }
            case null, default -> {
            }
        }
    }

    /**
     * The members of a type that the place can access: static ones with {@code statics}, instance ones with
     * {@code instances}, nested types with {@code nestedTypes}. Those declared in the type itself rank {@code rank},
     * inherited ones next, and {@code Object}'s last; with {@code namesOnly}, methods are inserted without parentheses,
     * as in an import or a method reference.
     */
    private void members(Scope scope,
                         DeclaredType declared,
                         boolean statics,
                         boolean instances,
                         boolean nestedTypes,
                         int rank,
                         boolean namesOnly) {
        if (!(declared.asElement() instanceof TypeElement owner)) {
            return;
        }
        for (var element : elements.getAllMembers(owner)) {
            var kind = element.getKind();
            var nested = (element instanceof TypeElement);
            if ((kind == ElementKind.CONSTRUCTOR) || (kind == ElementKind.STATIC_INIT) || (kind == ElementKind.INSTANCE_INIT)) {
                continue;
            }
            var isStatic = nested || element.getModifiers().contains(Modifier.STATIC);
            if ((nested && !nestedTypes) || (!nested && isStatic && !statics) || (!isStatic && !instances)) {
                continue;
            }
            if (!trees.isAccessible(scope, element, declared)) {
                continue;
            }
            var enclosing = element.getEnclosingElement();
            var memberRank = rank;
            if (isObject(enclosing)) {
                memberRank = 3;
            } else if (!enclosing.equals(owner)) {
                memberRank = rank + 1;
            }
            switch (element) {
                case TypeElement type -> addType(type, memberRank, false);
                case ExecutableElement method -> addMethod(method, declared, memberRank, namesOnly);
                case VariableElement field -> addVariable(field, declared, Kind.FIELD, memberRank);
                default -> {
                }
            }
        }
    }

    /**
     * Where there is no dot: by what may stand there.
     */
    private void plain(CompilationUnitTree unit, TreePath path, IdentifierTree identifier) {
        var parent = path.getParentPath().getLeaf();
        var scope = trees.getScope(path);
        if (parent instanceof ImportTree) {
            for (var name : subpackages("")) {
                add(new Completion(name, name, "package", Kind.PACKAGE, name, name.length(), 4, null));
            }
            return;
        }
        if ((parent instanceof NewClassTree created) && (created.getIdentifier() == identifier)) {
            place = Place.NEW;
            types(unit, scope, true);
            return;
        }
        if (typePosition(parent, identifier)) {
            place = Place.TYPE;
            types(unit, scope, false);
            TYPE_KEYWORDS.forEach(keyword -> keyword(keyword, 5));
            if ((parent instanceof VariableTree) && (path.getParentPath().getParentPath().getLeaf() instanceof ClassTree)) {
                DECLARATION_KEYWORDS.forEach(keyword -> keyword(keyword, 5));
            }
            return;
        }
        place = Place.CODE;
        locals(scope);
        enclosingMembers(scope);
        types(unit, scope, false);
        TYPE_KEYWORDS.forEach(keyword -> keyword(keyword, 5));
        STATEMENT_KEYWORDS.forEach(keyword -> keyword(keyword, 5));
    }

    /**
     * Whether only a type can stand where the name is: a declaration's type, a type argument, what a class extends, a
     * cast's or an {@code instanceof}'s type, and so on.
     */
    private static boolean typePosition(Tree parent, Tree name) {
        return switch (parent) {
            case VariableTree variable -> variable.getType() == name;
            case MethodTree method -> (method.getReturnType() == name) || method.getThrows().contains(name);
            case ClassTree type -> (type.getExtendsClause() == name) || type.getImplementsClause().contains(name);
            case TypeCastTree cast -> cast.getType() == name;
            case InstanceOfTree test -> test.getType() == name;
            case NewArrayTree array -> array.getType() == name;
            case ParameterizedTypeTree _, ArrayTypeTree _, UnionTypeTree _ -> true;
            default -> false;
        };
    }

    /**
     * The local variables and parameters in scope, nearest first.
     */
    private void locals(Scope scope) {
        for (var at = scope; at != null; at = at.getEnclosingScope()) {
            for (var element : at.getLocalElements()) {
                var name = element.getSimpleName().toString();
                if ((element instanceof VariableElement variable) && !name.equals("this") && !name.equals("super")) {
                    addVariable(variable, null, Kind.LOCAL, 0);
                }
            }
        }
    }

    /**
     * The members of the classes around the place, innermost first: in a static method, or a class nested statically,
     * the instance members of the classes outside are out of reach.
     */
    private void enclosingMembers(Scope scope) {
        var method = scope.getEnclosingMethod();
        var staticOnly = (method != null) && method.getModifiers().contains(Modifier.STATIC);
        var rank = 1;
        for (var type = scope.getEnclosingClass(); type != null; type = enclosingType(type)) {
            if (type.asType() instanceof DeclaredType declared) {
                members(scope, declared, true, !staticOnly, true, rank, false);
            }
            staticOnly = staticOnly || type.getModifiers().contains(Modifier.STATIC);
            rank = 2;
        }
    }

    private static TypeElement enclosingType(TypeElement type) {
        for (var at = type.getEnclosingElement(); at != null; at = at.getEnclosingElement()) {
            if (at instanceof TypeElement outer) {
                return outer;
            }
            if (at instanceof PackageElement) {
                return null;
            }
        }
        return null;
    }

    /**
     * The classes in scope: imported (one by one or by package), of {@code java.lang}, declared in the file, and of
     * the file's package. With {@code creating}, as after {@code new}, they are inserted with parentheses.
     */
    private void types(CompilationUnitTree unit, Scope scope, boolean creating) {
        for (var at = scope; at != null; at = at.getEnclosingScope()) {
            for (var element : at.getLocalElements()) {
                if (element instanceof TypeElement type) {
                    addType(type, 4, creating);
                }
            }
        }
        var packageName = (unit.getPackageName() == null) ? "" : unit.getPackageName().toString();
        var pack = elements.getPackageElement(packageName);
        if (pack != null) {
            for (var type : ElementFilter.typesIn(pack.getEnclosedElements())) {
                if (trees.isAccessible(scope, type)) {
                    addType(type, 4, creating);
                }
            }
        }
    }

    /**
     * The classes and packages of a package, as after {@code java.util.} or in an import.
     */
    private void packageMembers(Scope scope, PackageElement pack) {
        for (var type : ElementFilter.typesIn(pack.getEnclosedElements())) {
            if (trees.isAccessible(scope, type)) {
                addType(type, 0, false);
            }
        }
        for (var name : subpackages(pack.getQualifiedName().toString())) {
            add(new Completion(name, name, "package", Kind.PACKAGE, name, name.length(), 1, null));
        }
    }

    /**
     * The next part of the names of the packages under {@code parent} (all top-level ones for {@code ""}): the JDK's,
     * from its modules, and the project's, from the folders of its source roots.
     */
    private List<String> subpackages(String parent) {
        var names = new TreeSet<String>();
        var prefix = parent.isEmpty() ? "" : parent + ".";
        for (var module : elements.getAllModuleElements()) {
            for (var pack : ElementFilter.packagesIn(module.getEnclosedElements())) {
                var name = pack.getQualifiedName().toString();
                if (name.startsWith(prefix) && (name.length() > prefix.length())) {
                    var rest = name.substring(prefix.length());
                    var dot = rest.indexOf('.');
                    names.add((dot < 0) ? rest : rest.substring(0, dot));
                }
            }
        }
        for (var root : sourceRoots) {
            var folder = parent.isEmpty() ? root : root.resolve(parent.replace('.', '/'));
            if (!Files.isDirectory(folder)) {
                continue;
            }
            try (var children = Files.list(folder)) {
                children.filter(Files::isDirectory)
                    .map(child -> child.getFileName().toString())
                    .filter(SourceVersion::isIdentifier)
                    .forEach(names::add);
            } catch (IOException _) {
                // An unreadable folder has no packages to offer.
            }
        }
        return List.copyOf(names);
    }

    private void addMethod(ExecutableElement method, DeclaredType owner, int rank, boolean namesOnly) {
        var type = method.asType();
        if (owner != null) {
            try {
                type = types.asMemberOf(owner, method);
            } catch (IllegalArgumentException _) {
                // Not a member of the owner as javac sees it: shown as declared.
            }
        }
        var parameterTypes = (type instanceof ExecutableType executable) ? executable.getParameterTypes() : List.<TypeMirror>of();
        var returnType = (type instanceof ExecutableType executable) ? executable.getReturnType() : method.getReturnType();
        var parameters = new ArrayList<String>();
        for (var i = 0; i < method.getParameters().size(); i++) {
            var parameterType = (i < parameterTypes.size()) ? parameterTypes.get(i) : method.getParameters().get(i).asType();
            var shown = JavaAnalyzer.simple(parameterType);
            if (method.isVarArgs() && (i == method.getParameters().size() - 1) && shown.endsWith("[]")) {
                shown = shown.substring(0, shown.length() - 2) + "...";
            }
            var name = method.getParameters().get(i).getSimpleName().toString();
            parameters.add(UNNAMED.matcher(name).matches() ? shown : shown + " " + name);
        }
        var name = method.getSimpleName().toString();
        var label = name + "(" + String.join(", ", parameters) + ")";
        var detail = JavaAnalyzer.simple(returnType);
        if (namesOnly) {
            add(new Completion(name, label, detail, Kind.METHOD, name, name.length(), rank, null, DocLinks.key(method)));
            return;
        }
        var caret = parameters.isEmpty() ? name.length() + 2 : name.length() + 1;
        add(new Completion(name, label, detail, Kind.METHOD, name + "()", caret, rank, null, DocLinks.key(method)));
    }

    private void addVariable(VariableElement variable, DeclaredType owner, Kind kind, int rank) {
        var type = variable.asType();
        if (owner != null) {
            try {
                type = types.asMemberOf(owner, variable);
            } catch (IllegalArgumentException _) {
                // Not a member of the owner as javac sees it: shown as declared.
            }
        }
        var name = variable.getSimpleName().toString();
        add(new Completion(name, name, JavaAnalyzer.simple(type), kind, name, name.length(), rank, null, DocLinks.key(variable)));
    }

    private void addType(TypeElement type, int rank, boolean creating) {
        var name = type.getSimpleName().toString();
        if (name.isEmpty()) {
            return;
        }
        var enclosing = type.getEnclosingElement();
        var detail = switch (enclosing) {
            case PackageElement pack -> pack.getQualifiedName().toString();
            case TypeElement outer -> outer.getQualifiedName().toString();
            default -> "";
        };
        if (!creating) {
            add(new Completion(name, name, detail, Kind.TYPE, name, name.length(), rank, null, DocLinks.key(type)));
            return;
        }
        var takesArguments = ElementFilter.constructorsIn(type.getEnclosedElements()).stream()
            .anyMatch(constructor -> !constructor.getParameters().isEmpty());
        var caret = takesArguments ? name.length() + 1 : name.length() + 2;
        add(new Completion(name, name, detail, Kind.TYPE, name + "()", caret, rank, null, DocLinks.key(type)));
    }

    private void keyword(String keyword, int rank) {
        add(new Completion(keyword, keyword, "", Kind.KEYWORD, keyword, keyword.length(), rank, null));
    }

    private void add(Completion completion) {
        found.putIfAbsent(completion.kind() + " " + completion.label(), completion);
    }

    private static boolean isObject(Element element) {
        return (element instanceof TypeElement type) && type.getQualifiedName().contentEquals("java.lang.Object");
    }
}
