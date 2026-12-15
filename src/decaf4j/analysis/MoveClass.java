package decaf4j.analysis;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.util.TreePathScanner;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;

/**
 * Move (F6) for a class, as IntelliJ IDEA's: moves the top-level class the caret is in to another package, with its file,
 * under the same source root. Its file's package declaration changes, and it imports what it used from its old package;
 * imports of it and qualified names of it change to the new package; a file that used it without an import (one of its
 * old package, or one importing the old package with {@code .*}) imports it. A file declaring more than one top-level
 * class is refused, as only its class's name says where its file goes.
 */
public final class MoveClass {

    /**
     * What Move would move, for its dialog: the class's name and its package.
     */
    public value record Target(String name, String packageName) {
    }

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final List<Path> javaFiles;
    private final BooleanSupplier cancelled;

    MoveClass(JavaAnalyzer analyzer, Path file, String text, Map<Path, String> unsaved, List<Path> javaFiles, BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.javaFiles = javaFiles;
        this.cancelled = cancelled;
    }

    Target target(Pos pos) throws IOException {
        var batch = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var moved = movedClass(batch, pos);
        return new Target(moved.getSimpleName().toString(), packageOf(moved));
    }

    Refactoring move(Pos pos, String targetPackage) throws IOException {
        var newPackage = targetPackage.strip();
        if (newPackage.isEmpty()) {
            throw new IllegalArgumentException("a class in the default package cannot be imported: name a package");
        }
        for (var part : newPackage.split("\\.", -1)) {
            if (!SourceVersion.isIdentifier(part) || SourceVersion.isKeyword(part)) {
                throw new IllegalArgumentException("“" + newPackage + "” is not a package name");
            }
        }
        var alone = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var name = movedClass(alone, pos).getSimpleName().toString();
        var naming = JavaAnalyzer.filesNaming(file, text, name, unsaved, javaFiles, cancelled);
        var batch = analyzer.analyseTogether(naming, unsaved, Set.of(), cancelled);
        var moved = movedClass(batch, pos);
        var oldPackage = packageOf(moved);
        if (oldPackage.equals(newPackage)) {
            throw new IllegalArgumentException(name + " is in " + newPackage + " already");
        }
        var root = JavaSetup.sourceRoot(file, text);
        for (var sourceRoot : analyzer.setup().sourceRoots()) {
            if (file.startsWith(sourceRoot)) {
                root = sourceRoot;
            }
        }
        var target = root.resolve(newPackage.replace(".", file.getFileSystem().getSeparator())).resolve(name + ".java");
        if (Files.exists(target)) {
            throw new IllegalArgumentException(root.relativize(target) + " exists already");
        }
        var oldQualified = oldPackage.isEmpty() ? name : oldPackage + "." + name;
        var newQualified = newPackage + "." + name;
        var changes = new ArrayList<Refactoring.FileChange>();
        for (var unit : batch.units) {
            var path = batch.path(unit);
            var edits = new TextEdits(batch.text(unit));
            qualifiedNames(batch, unit, moved, newQualified, edits);
            if (path.equals(file)) {
                movedFile(batch, unit, moved, oldPackage, newPackage, edits);
                changes.add(edits.change(path, target));
                continue;
            }
            importWhereNeeded(batch, unit, moved, newPackage, newQualified, edits);
            if (!edits.isEmpty()) {
                changes.add(edits.change(path, null));
            }
        }
        var title = "Move " + name + " to " + newPackage;
        var refactoring = new Refactoring(title, changes, List.of());
        var conflicts = Refactorings.newErrors(
            analyzer,
            batch,
            unsaved,
            changes,
            message -> message.replace(newQualified, oldQualified),
            cancelled
        );
        return refactoring.withConflicts(conflicts);
    }

    /**
     * The file's top-level class, which must be the only one it declares.
     */
    private TypeElement movedClass(JavaAnalyzer.Batch batch, Pos pos) {
        var unit = batch.unit(file);
        var types = new ArrayList<ClassTree>();
        for (var declaration : unit.getTypeDecls()) {
            if (declaration instanceof ClassTree type) {
                types.add(type);
            }
        }
        if (types.size() != 1) {
            throw new IllegalArgumentException(types.isEmpty() ? "the file declares no class" : "the file declares more than one class");
        }
        var path = batch.context.trees.getPath(unit, types.getFirst());
        if (!(batch.context.trees.getElement(path) instanceof TypeElement type)) {
            throw new IllegalArgumentException("javac cannot make out the file's class");
        }
        return type;
    }

    private static String packageOf(TypeElement type) {
        for (Element at = type; at != null; at = at.getEnclosingElement()) {
            if (at instanceof PackageElement pkg) {
                return pkg.getQualifiedName().toString();
            }
        }
        return "";
    }

    /**
     * The moved class's own file: its package declaration, and imports of what it used from its old package.
     */
    private static void movedFile(JavaAnalyzer.Batch batch,
                                  CompilationUnitTree unit,
                                  TypeElement moved,
                                  String oldPackage,
                                  String newPackage,
                                  TextEdits edits) {
        var context = batch.context;
        var source = batch.text(unit);
        if (unit.getPackageName() != null) {
            var start = (int) context.positions.getStartPosition(unit.getPackageName());
            var end = (int) context.positions.getEndPosition(unit.getPackageName());
            edits.replace(start, end, newPackage);
        } else {
            var first = unit.getImports().isEmpty() ? unit.getTypeDecls().getFirst() : unit.getImports().getFirst();
            var at = Snippets.lineStart(source, (int) context.positions.getStartPosition(first));
            edits.insert(at, "package " + newPackage + ";\n\n");
        }
        if (oldPackage.isEmpty()) {
            return;
        }
        var imported = imports(unit);
        var needed = new LinkedHashSet<String>();
        for (var use : context.names(unit)) {
            if (!(use.element() instanceof TypeElement type) || (type.getEnclosingElement().getKind() != ElementKind.PACKAGE)) {
                continue;
            }
            if (type.equals(moved) || !packageOf(type).equals(oldPackage)) {
                continue;
            }
            var simple = (use.start() == 0) || (source.charAt(use.start() - 1) != '.');
            var qualified = type.getQualifiedName().toString();
            if (simple && !imported.contains(qualified)) {
                needed.add(qualified);
            }
        }
        Snippets.addImports(edits, needed);
    }

    /**
     * Changes a file's qualified names of the class, in its imports too, to the new package.
     */
    private static void qualifiedNames(JavaAnalyzer.Batch batch,
                                       CompilationUnitTree unit,
                                       TypeElement moved,
                                       String newQualified,
                                       TextEdits edits) {
        var context = batch.context;
        var source = batch.text(unit);
        var oldQualified = moved.getQualifiedName().toString();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitMemberSelect(MemberSelectTree select, Void unused) {
                var element = context.trees.getElement(getCurrentPath());
                var start = (int) context.positions.getStartPosition(select);
                var end = (int) context.positions.getEndPosition(select);
                if (moved.equals(element) && (start >= 0) && Snippets.normalized(source.substring(start, end)).equals(oldQualified)) {
                    edits.replace(start, end, newQualified);
                    return null;
                }
                return super.visitMemberSelect(select, unused);
            }
        }.scan(unit, null);
    }

    /**
     * Adds an import of the class to another file that uses it by its simple name without importing it by name.
     */
    private static void importWhereNeeded(JavaAnalyzer.Batch batch,
                                          CompilationUnitTree unit,
                                          TypeElement moved,
                                          String newPackage,
                                          String newQualified,
                                          TextEdits edits) {
        var context = batch.context;
        var source = batch.text(unit);
        var oldQualified = moved.getQualifiedName().toString();
        var filePackage = (unit.getPackageName() == null) ? "" : unit.getPackageName().toString();
        if (filePackage.equals(newPackage) || imports(unit).contains(oldQualified)) {
            return;
        }
        for (var use : context.names(unit)) {
            var refersToMoved = moved.equals(use.element()) ||
                ((use.constructor() != null) && moved.equals(use.constructor().getEnclosingElement()));
            var simple = (use.start() == 0) || (source.charAt(use.start() - 1) != '.');
            if (refersToMoved && simple && !inImport(context, unit, use.start())) {
                Snippets.addImports(edits, List.of(newQualified));
                return;
            }
        }
    }

    /**
     * The classes a file imports by name.
     */
    private static Set<String> imports(CompilationUnitTree unit) {
        var found = new LinkedHashSet<String>();
        for (ImportTree each : unit.getImports()) {
            if (!each.isStatic()) {
                found.add(each.getQualifiedIdentifier().toString());
            }
        }
        return found;
    }

    private static boolean inImport(JavaAnalyzer.Context context, CompilationUnitTree unit, int offset) {
        for (ImportTree each : unit.getImports()) {
            if ((context.positions.getStartPosition(each) <= offset) && (offset < context.positions.getEndPosition(each))) {
                return true;
            }
        }
        return false;
    }
}
