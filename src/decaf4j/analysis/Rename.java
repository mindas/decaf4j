package decaf4j.analysis;

import com.sun.source.doctree.DocCommentTree;
import com.sun.source.doctree.IdentifierTree;
import com.sun.source.doctree.ReferenceTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.DocTreePath;
import com.sun.source.util.DocTreePathScanner;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

/**
 * Rename (Shift+F6), as IntelliJ IDEA's: renames a variable, parameter, field, method, class, interface, enum, record,
 * record component, enum constant or type parameter where it is declared and wherever javac resolves a name to it, in
 * the code and in doc comments' {@code {@link}}, {@code @see} and {@code @param}. A method is renamed with the methods
 * it overrides and those overriding it, which must all be in the project's sources; a class with its constructors, and
 * a top-level class with its file when the file is named after it; a record component with its field, its accessor
 * (and what that overrides) and the canonical constructor's parameter. What only its own file can use (a local, a
 * parameter, a private member) is looked for there alone; anything else in the files of the project that have its name
 * in them.
 */
public final class Rename {

    /**
     * What Rename renames: its name, what kind of declaration it is (as "method"), and how javac describes it.
     */
    public value record Target(String name, String kind, String description) {
    }

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final List<Path> javaFiles;
    private final BooleanSupplier cancelled;

    Rename(JavaAnalyzer analyzer, Path file, String text, Map<Path, String> unsaved, List<Path> javaFiles, BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.javaFiles = javaFiles;
        this.cancelled = cancelled;
    }

    Target target(Pos pos) throws IOException {
        var batch = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var element = renamed(batch, pos);
        if (element == null) {
            return null;
        }
        return new Target(element.getSimpleName().toString(), kind(element), JavaAnalyzer.describe(element));
    }

    /**
     * The refactoring that renames what is at {@code pos} to {@code newName}; null when nothing there can be renamed.
     * Throws {@link IllegalArgumentException}, saying why, when it cannot be renamed to that name.
     */
    Refactoring rename(Pos pos, String newName) throws IOException {
        var alone = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var element = renamed(alone, pos);
        if (element == null) {
            return null;
        }
        var oldName = element.getSimpleName().toString();
        if (!SourceVersion.isIdentifier(newName) || SourceVersion.isKeyword(newName)) {
            throw new IllegalArgumentException("“" + newName + "” is not a Java name");
        }
        if (newName.equals(oldName)) {
            throw new IllegalArgumentException("the new name is the same as the old one");
        }
        var batch = alone;
        if (!onlyInItsFile(element)) {
            var naming = JavaAnalyzer.filesNaming(file, text, oldName, unsaved, javaFiles, cancelled);
            batch = analyzer.analyseTogether(naming, unsaved, Set.of(), cancelled);
            element = renamed(batch, pos);
            if (element == null) {
                return null;
            }
        }
        var family = family(batch, element);
        var edits = new LinkedHashMap<Path, TreeMap<Integer, Integer>>();
        for (var unit : batch.units) {
            var found = occurrences(batch, unit, family, oldName);
            if (!found.isEmpty()) {
                edits.put(batch.path(unit), found);
            }
        }
        var changes = new ArrayList<Refactoring.FileChange>();
        var moved = movedFile(batch, family, oldName, newName);
        for (var entry : edits.entrySet()) {
            var path = entry.getKey();
            var unit = batch.unit(path);
            var before = batch.text(unit);
            var lines = JavaAnalyzer.Lines.of(before);
            var fileEdits = new ArrayList<FileAnalysis.Edit>();
            entry.getValue().forEach((start, end) -> fileEdits.add(new FileAnalysis.Edit(lines.pos(start), lines.pos(end), newName)));
            var movedTo = path.equals((moved == null) ? null : moved.getKey()) ? moved.getValue() : null;
            changes.add(new Refactoring.FileChange(path, before, fileEdits, movedTo));
        }
        var title = "Rename " + kind(element) + " " + oldName + " to " + newName;
        var refactoring = new Refactoring(title, changes, List.of());
        var conflicts = Refactorings.newErrors(analyzer, batch, unsaved, changes, message -> message.replace(newName, oldName), cancelled);
        return refactoring.withConflicts(conflicts);
    }

    /**
     * What the name at {@code pos} declares or refers to, when it can be renamed: declared in the project's sources, and
     * not a package; a constructor stands for its class.
     */
    private Element renamed(JavaAnalyzer.Batch batch, Pos pos) {
        var unit = batch.unit(file);
        if (unit == null) {
            return null;
        }
        var offset = batch.context.lines(unit).offset(pos);
        var element = batch.context.elementAt(unit, offset);
        if (element == null) {
            return null;
        }
        if (element.getKind() == ElementKind.CONSTRUCTOR) {
            element = element.getEnclosingElement();
        }
        if ((element.getKind() == ElementKind.PACKAGE) || (element.getKind() == ElementKind.MODULE)) {
            return null;
        }
        var source = (element.getKind() == ElementKind.METHOD) ? declaredMethod(batch, (ExecutableElement) element) : element;
        if (!inProject(batch, source)) {
            var record = JavaAnalyzer.Context.component(element);
            if ((record == null) || !inProject(batch, record.getEnclosingElement())) {
                throw new IllegalArgumentException(JavaAnalyzer.describe(element) + " is not declared in the project's sources");
            }
        }
        return element;
    }

    /**
     * Whether an element is declared in the project's sources: in a file the batch analysed, or in one javac read from
     * the signatures in its place (as it reads every project file a batch does not analyse, when there are signatures).
     */
    static boolean inProject(JavaAnalyzer.Batch batch, Element element) {
        if (batch.context.trees.getPath(element) != null) {
            return true;
        }
        return batch.context.declaration(element) instanceof Declaration.InSource;
    }

    /**
     * The method itself, or for a record's implicit accessor its record, which is in the source.
     */
    private static Element declaredMethod(JavaAnalyzer.Batch batch, ExecutableElement method) {
        if ((batch.context.trees.getPath(method) == null) && (JavaAnalyzer.Context.component(method) != null)) {
            return method.getEnclosingElement();
        }
        return method;
    }

    /**
     * Whether only the file it is declared in can use it: a local or parameter (of any kind), a type parameter, or a
     * private member or local class.
     */
    private static boolean onlyInItsFile(Element element) {
        return switch (element.getKind()) {
            case LOCAL_VARIABLE, PARAMETER, EXCEPTION_PARAMETER, RESOURCE_VARIABLE, BINDING_VARIABLE, TYPE_PARAMETER -> true;
            default -> element.getModifiers().contains(Modifier.PRIVATE) ||
                (element.getEnclosingElement() instanceof ExecutableElement);
        };
    }

    /**
     * Everything renamed with {@code element}.
     */
    static Set<Element> family(JavaAnalyzer.Batch batch, Element element) {
        var family = new LinkedHashSet<Element>();
        Element component = JavaAnalyzer.Context.component(element);
        if (element.getKind() == ElementKind.RECORD_COMPONENT) {
            component = element;
        } else if ((element.getKind() == ElementKind.FIELD) && (element.getEnclosingElement().getKind() == ElementKind.RECORD)) {
            component = componentNamed((TypeElement) element.getEnclosingElement(), element.getSimpleName().toString());
        }
        if (component != null) {
            addComponent(batch, component, family);
            return family;
        }
        family.add(element);
        if (element instanceof TypeElement type) {
            family.addAll(ElementFilter.constructorsIn(type.getEnclosedElements()));
        } else if (element.getKind() == ElementKind.METHOD) {
            addOverrides(batch, (ExecutableElement) element, family);
        }
        return family;
    }

    private static Element componentNamed(TypeElement record, String name) {
        for (var component : ElementFilter.recordComponentsIn(record.getEnclosedElements())) {
            if (component.getSimpleName().contentEquals(name)) {
                return component;
            }
        }
        return null;
    }

    /**
     * A record component with its field, its accessor and what that overrides, and the canonical constructor's
     * parameter, written or not.
     */
    private static void addComponent(JavaAnalyzer.Batch batch, Element component, Set<Element> family) {
        var record = (TypeElement) component.getEnclosingElement();
        var name = component.getSimpleName();
        family.add(component);
        for (var field : ElementFilter.fieldsIn(record.getEnclosedElements())) {
            if (field.getSimpleName().equals(name)) {
                family.add(field);
            }
        }
        var componentTypes = ElementFilter.recordComponentsIn(record.getEnclosedElements())
            .stream()
            .map(each -> batch.context.types.erasure(each.asType()).toString())
            .toList();
        for (var constructor : ElementFilter.constructorsIn(record.getEnclosedElements())) {
            var parameterTypes = constructor.getParameters()
                .stream()
                .map(each -> batch.context.types.erasure(each.asType()).toString())
                .toList();
            if (!parameterTypes.equals(componentTypes)) {
                continue;
            }
            for (var parameter : constructor.getParameters()) {
                if (parameter.getSimpleName().equals(name)) {
                    family.add(parameter);
                }
            }
        }
        for (var method : ElementFilter.methodsIn(record.getEnclosedElements())) {
            if (method.getSimpleName().equals(name) && method.getParameters().isEmpty()) {
                addOverrides(batch, method, family);
            }
        }
    }

    /**
     * A method with the methods it overrides and those overriding it, and theirs, among the batch's files; throws
     * {@link IllegalArgumentException} when one is a library's or the JDK's, whose name cannot change.
     */
    private static void addOverrides(JavaAnalyzer.Batch batch, ExecutableElement method, Set<Element> family) {
        var context = batch.context;
        var declared = declaredTypes(batch);
        var waiting = new ArrayDeque<ExecutableElement>();
        waiting.add(method);
        family.add(method);
        while (!waiting.isEmpty()) {
            var next = waiting.poll();
            var owner = (TypeElement) next.getEnclosingElement();
            for (var supertype : supertypes(batch, owner)) {
                for (var candidate : ElementFilter.methodsIn(supertype.getEnclosedElements())) {
                    if (candidate.getSimpleName().equals(next.getSimpleName()) && context.elements.overrides(next, candidate, owner)) {
                        if (!inProject(batch, candidate)) {
                            var overridden = JavaAnalyzer.describe(candidate);
                            throw new IllegalArgumentException(
                                JavaAnalyzer.describe(next) + " overrides " + overridden + ", which is not in the project's sources"
                            );
                        }
                        if (family.add(candidate)) {
                            waiting.add(candidate);
                        }
                    }
                }
            }
            for (var type : declared) {
                for (var candidate : ElementFilter.methodsIn(type.getEnclosedElements())) {
                    if (candidate.getSimpleName().equals(next.getSimpleName()) &&
                        context.elements.overrides(candidate, next, type) &&
                        family.add(candidate)) {
                        waiting.add(candidate);
                    }
                }
            }
        }
    }

    /**
     * Every type a type extends or implements, however far up, but not itself.
     */
    private static List<TypeElement> supertypes(JavaAnalyzer.Batch batch, TypeElement type) {
        var found = new ArrayList<TypeElement>();
        var seen = new HashSet<String>();
        var waiting = new ArrayDeque<TypeMirror>(batch.context.types.directSupertypes(type.asType()));
        while (!waiting.isEmpty()) {
            var next = waiting.poll();
            if ((next instanceof DeclaredType declared) && (declared.asElement() instanceof TypeElement supertype)) {
                if (seen.add(supertype.getQualifiedName().toString())) {
                    found.add(supertype);
                    waiting.addAll(batch.context.types.directSupertypes(next));
                }
            }
        }
        return found;
    }

    /**
     * The types the batch's files declare, nested, local and anonymous ones too.
     */
    private static List<TypeElement> declaredTypes(JavaAnalyzer.Batch batch) {
        var found = new ArrayList<TypeElement>();
        for (var unit : batch.units) {
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitClass(ClassTree tree, Void unused) {
                    if (batch.context.trees.getElement(getCurrentPath()) instanceof TypeElement type) {
                        found.add(type);
                    }
                    return super.visitClass(tree, unused);
                }
            }.scan(unit, null);
        }
        return found;
    }

    /**
     * Where a file names the family by its old name, as start and end offsets: names javac resolves to it, and doc
     * comments' references and parameter names.
     */
    static TreeMap<Integer, Integer> occurrences(JavaAnalyzer.Batch batch, CompilationUnitTree unit, Set<Element> family, String oldName) {
        var found = new TreeMap<Integer, Integer>();
        var source = batch.text(unit);
        for (var use : batch.context.names(unit)) {
            if (family.contains(use.element()) &&
                source.startsWith(oldName, use.start()) &&
                (use.end() - use.start() == oldName.length())) {
                found.put(use.start(), use.end());
            }
        }
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                documented(getCurrentPath());
                return super.visitClass(tree, unused);
            }

            @Override
            public Void visitMethod(MethodTree tree, Void unused) {
                documented(getCurrentPath());
                return super.visitMethod(tree, unused);
            }

            @Override
            public Void visitVariable(VariableTree tree, Void unused) {
                documented(getCurrentPath());
                return super.visitVariable(tree, unused);
            }

            private void documented(TreePath path) {
                var comment = batch.docs.getDocCommentTree(path);
                if (comment != null) {
                    inComment(batch, unit, path, comment, family, oldName, found);
                }
            }
        }.scan(unit, null);
        return found;
    }

    private static void inComment(JavaAnalyzer.Batch batch,
                                  CompilationUnitTree unit,
                                  TreePath path,
                                  DocCommentTree comment,
                                  Set<Element> family,
                                  String oldName,
                                  TreeMap<Integer, Integer> found) {
        var source = batch.text(unit);
        var positions = batch.docs.getSourcePositions();
        var renamesType = family.stream().anyMatch(element -> element instanceof TypeElement);
        new DocTreePathScanner<Void, Void>() {
            @Override
            public Void visitReference(ReferenceTree reference, Void unused) {
                var start = (int) positions.getStartPosition(comment, reference);
                var end = (int) positions.getEndPosition(comment, reference);
                if ((start < 0) || (end <= start) || (end > source.length())) {
                    return null;
                }
                var element = batch.docs.getElement(getCurrentPath());
                var signature = source.substring(start, end);
                var hash = signature.indexOf('#');
                var paren = signature.indexOf('(');
                var typeEnd = (hash >= 0) ? hash : ((paren >= 0) ? paren : signature.length());
                var memberEnd = (paren >= 0) ? paren : signature.length();
                var owner = (element == null) ? null : element.getEnclosingElement();
                if ((element != null) && family.contains(element) && (hash >= 0)) {
                    put(start + hash + 1, start + memberEnd);
                }
                var typeNamed = (element != null) && (hash < 0) && family.contains(element);
                var ownerNamed = (hash >= 0) && (owner != null) && family.contains(owner);
                if (typeNamed || ownerNamed) {
                    var dot = signature.lastIndexOf('.', typeEnd - 1);
                    put(start + dot + 1, start + typeEnd);
                }
                if (renamesType && (paren >= 0)) {
                    for (var at = JavaAnalyzer.wordIndex(source, oldName, start + paren, end); at >= 0;
                         at = JavaAnalyzer.wordIndex(source, oldName, at + oldName.length(), end)) {
                        put(at, at + oldName.length());
                    }
                }
                return null;
            }

            @Override
            public Void visitIdentifier(IdentifierTree identifier, Void unused) {
                var element = batch.docs.getElement(getCurrentPath());
                if ((element != null) && family.contains(element)) {
                    var start = (int) positions.getStartPosition(comment, identifier);
                    put(start, start + oldName.length());
                }
                return null;
            }

            private void put(int start, int end) {
                if ((start >= 0) && (end <= source.length()) && source.substring(start, end).equals(oldName)) {
                    found.put(start, end);
                }
            }
        }.scan(new DocTreePath(path, comment), null);
    }

    /**
     * The file renamed with a top-level class named as its file, and its new path; null when none is.
     */
    private Map.Entry<Path, Path> movedFile(JavaAnalyzer.Batch batch, Set<Element> family, String oldName, String newName) {
        for (var element : family) {
            if (!(element instanceof TypeElement type) || (type.getEnclosingElement().getKind() != ElementKind.PACKAGE)) {
                continue;
            }
            var path = batch.context.trees.getPath(type);
            if (path == null) {
                continue;
            }
            var from = batch.path(path.getCompilationUnit());
            if ((from != null) && from.getFileName().toString().equals(oldName + ".java")) {
                var to = from.resolveSibling(newName + ".java");
                if (Files.exists(to)) {
                    throw new IllegalArgumentException(to.getFileName() + " already exists");
                }
                return Map.entry(from, to);
            }
        }
        return null;
    }

    /**
     * What a declaration is called in the dialog: "method", "class", "record component" and so on.
     */
    static String kind(Element element) {
        return switch (element.getKind()) {
            case LOCAL_VARIABLE, RESOURCE_VARIABLE, BINDING_VARIABLE -> "variable";
            case PARAMETER, EXCEPTION_PARAMETER -> "parameter";
            case FIELD -> (element.getEnclosingElement().getKind() == ElementKind.RECORD) ? "record component" : "field";
            case ENUM_CONSTANT -> "enum constant";
            case RECORD_COMPONENT -> "record component";
            case METHOD -> (JavaAnalyzer.Context.component(element) != null) ? "record component" : "method";
            case CONSTRUCTOR, CLASS -> "class";
            case INTERFACE -> "interface";
            case ENUM -> "enum";
            case RECORD -> "record";
            case ANNOTATION_TYPE -> "annotation";
            case TYPE_PARAMETER -> "type parameter";
            default -> element.getKind().toString().toLowerCase(Locale.ROOT);
        };
    }
}
