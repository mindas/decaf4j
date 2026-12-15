package decaf4j.analysis;

import com.google.common.collect.ImmutableSetMultimap;
import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.SetMultimap;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ConstantCaseLabelTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.Elements;

/**
 * What a Java file's imports must supply, as javac resolved the file with the imports it has: the types and static
 * members its code names by their simple names and an import supplies, the names javac could not resolve, the
 * {@code java.lang} types it names, and the type names of each package and class an import could take with {@code *},
 * so that imports can be rewritten without making a name ambiguous.
 *
 * @param types          the types an import supplies, by the package or class they are in
 * @param statics        the static members a static import supplies, by their class
 * @param unresolved     simple names javac could not resolve, which an import the file has may still supply
 * @param javaLang       simple names of {@code java.lang} types the code uses, which an import with {@code *} could hide
 * @param packageName    the file's package, empty for the unnamed package
 * @param containerTypes the simple names of the types in each package or class an import could take with {@code *},
 *                       the file's own package and {@code java.lang} among them
 * @param classStatics   the simple names of the static members of each class a static import could take with {@code *}
 */
public value record ImportNeeds(List<Name> types,
                                List<Name> statics,
                                Set<String> unresolved,
                                Set<String> javaLang,
                                String packageName,
                                SetMultimap<String, String> containerTypes,
                                SetMultimap<String, String> classStatics) {

    /**
     * A name an import supplies: a type in a package or class, or a static member of a class.
     */
    public value record Name(String container, String simpleName) {

        public String qualified() {
            return container.isEmpty() ? simpleName : container + "." + simpleName;
        }
    }

    public ImportNeeds {
        types = List.copyOf(types);
        statics = List.copyOf(statics);
        unresolved = Set.copyOf(unresolved);
        javaLang = Set.copyOf(javaLang);
        containerTypes = ImmutableSetMultimap.copyOf(containerTypes);
        classStatics = ImmutableSetMultimap.copyOf(classStatics);
    }

    /**
     * What the imports of {@code unit}, which {@code task} has analysed, must supply.
     */
    static ImportNeeds of(JavacTask task, CompilationUnitTree unit) {
        var elements = task.getElements();
        var trees = Trees.instance(task);
        var packageName = (unit.getPackageName() == null) ? "" : unit.getPackageName().toString();
        var singles = new LinkedHashSet<String>();
        var stars = new LinkedHashSet<String>();
        var staticSingles = new LinkedHashSet<String>();
        var staticStars = new LinkedHashSet<String>();
        for (var importTree : unit.getImports()) {
            if (importTree.isModule()) {
                continue;
            }
            var name = importTree.getQualifiedIdentifier().toString();
            var star = name.endsWith(".*");
            var target = star ? name.substring(0, name.length() - 2) : name;
            if (importTree.isStatic()) {
                (star ? staticStars : staticSingles).add(target);
            } else {
                (star ? stars : singles).add(target);
            }
        }
        var types = new LinkedHashSet<Name>();
        var statics = new LinkedHashSet<Name>();
        var unresolved = new LinkedHashSet<String>();
        var javaLang = new LinkedHashSet<String>();
        new TreePathScanner<Void, Void>() {

            @Override
            public Void visitImport(ImportTree tree, Void unused) {
                return null;
            }

            @Override
            public Void visitIdentifier(IdentifierTree tree, Void unused) {
                var name = tree.getName().toString();
                var element = trees.getElement(getCurrentPath());
                if ((element == null) || ((element instanceof TypeElement) && (element.asType().getKind() == TypeKind.ERROR))) {
                    unresolved.add(name);
                    return null;
                }
                if ((element.getKind() == ElementKind.ENUM_CONSTANT) && isCaseLabel()) {
                    // case RED: names the constant without an import.
                    return null;
                }
                if (element instanceof TypeElement type) {
                    var container = containerName(type);
                    if (container.equals("java.lang") && (type.getEnclosingElement() instanceof PackageElement)) {
                        javaLang.add(name);
                    }
                    var qualified = type.getQualifiedName().toString();
                    var supplied = singles.contains(qualified) ||
                        stars.contains(container) ||
                        staticSingles.contains(qualified) ||
                        staticStars.contains(container);
                    if (supplied && !container.isEmpty()) {
                        types.add(new Name(container, name));
                    }
                } else if (element.getModifiers().contains(Modifier.STATIC) &&
                    (element.getEnclosingElement() instanceof TypeElement owner) &&
                    isMember(element)) {
                    var container = owner.getQualifiedName().toString();
                    if (staticSingles.contains(container + "." + name) || staticStars.contains(container)) {
                        statics.add(new Name(container, name));
                    }
                }
                return null;
            }

            private boolean isCaseLabel() {
                var parent = getCurrentPath().getParentPath();
                return (parent != null) &&
                    ((parent.getLeaf() instanceof ConstantCaseLabelTree) || (parent.getLeaf() instanceof CaseTree));
            }
        }.scan(unit, null);
        var containers = new LinkedHashSet<String>();
        containers.add("java.lang");
        containers.add(packageName);
        containers.addAll(stars);
        containers.addAll(staticStars);
        for (var type : types) {
            containers.add(type.container());
        }
        var containerTypes = LinkedHashMultimap.<String, String>create();
        for (var container : containers) {
            containerTypes.putAll(container, typesIn(elements, container, container.equals(packageName)));
        }
        var staticContainers = new LinkedHashSet<String>(staticStars);
        for (var member : statics) {
            staticContainers.add(member.container());
        }
        var classStatics = LinkedHashMultimap.<String, String>create();
        for (var container : staticContainers) {
            classStatics.putAll(container, staticsOf(elements, container));
        }
        return new ImportNeeds(
            new ArrayList<>(types),
            new ArrayList<>(statics),
            unresolved,
            javaLang,
            packageName,
            containerTypes,
            classStatics
        );
    }

    private static boolean isMember(Element element) {
        return switch (element.getKind()) {
            case FIELD, METHOD, ENUM_CONSTANT -> true;
            default -> false;
        };
    }

    /**
     * The package or class a type is declared in, as an import names it; empty for a type in the unnamed package.
     */
    private static String containerName(TypeElement type) {
        return switch (type.getEnclosingElement()) {
            case PackageElement pack -> pack.getQualifiedName().toString();
            case TypeElement outer -> outer.getQualifiedName().toString();
            default -> "";
        };
    }

    /**
     * The simple names of the types an import with {@code *} of {@code container} would supply: the public ones, or all
     * of them in the file's own package.
     */
    private static Set<String> typesIn(Elements elements, String container, boolean ownPackage) {
        Element found = elements.getPackageElement(container);
        if ((found == null) || found.getEnclosedElements().isEmpty()) {
            var type = elements.getTypeElement(container);
            found = (type != null) ? type : found;
        }
        var names = new LinkedHashSet<String>();
        if (found == null) {
            return names;
        }
        try {
            for (var enclosed : found.getEnclosedElements()) {
                if ((enclosed instanceof TypeElement) && (ownPackage || enclosed.getModifiers().contains(Modifier.PUBLIC))) {
                    names.add(enclosed.getSimpleName().toString());
                }
            }
        } catch (RuntimeException _) {
            // A class javac cannot read leaves the names it could.
        }
        return names;
    }

    private static Set<String> staticsOf(Elements elements, String container) {
        var names = new LinkedHashSet<String>();
        var type = elements.getTypeElement(container);
        if (type == null) {
            return names;
        }
        for (var enclosed : type.getEnclosedElements()) {
            if (enclosed.getModifiers().contains(Modifier.STATIC) && !enclosed.getModifiers().contains(Modifier.PRIVATE)) {
                names.add(enclosed.getSimpleName().toString());
            }
        }
        return names;
    }
}
