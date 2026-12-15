package decaf4j.analysis;

import com.sun.source.tree.AnnotatedTypeTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * Tells from a file's syntax tree alone, before javac works out any types, whether it may declare a subtype of some
 * types: whether a class it declares names one of them, by its simple name, after {@code extends} or {@code implements},
 * or an anonymous class is made from one. A file that does not cannot hold a subtype, so javac need not analyse it;
 * one that does is analysed to be sure, as a name may stand for another type of the same simple name.
 */
final class SubtypeCandidates {

    private SubtypeCandidates() {
    }

    /**
     * The simple names of the classes, interfaces, enums and records a file declares, nested ones included.
     */
    static Set<String> declaredNames(CompilationUnitTree unit) {
        var names = new HashSet<String>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                if (!tree.getSimpleName().isEmpty()) {
                    names.add(tree.getSimpleName().toString());
                }
                return super.visitClass(tree, unused);
            }
        }.scan(unit, null);
        return names;
    }

    /**
     * Whether a file declares a class whose supertypes, as written, include one of {@code names}, or makes an anonymous
     * class from one; adds the simple names of its named classes that do to {@code found}, as their subtypes are
     * subtypes too.
     */
    static boolean declaresSubtype(CompilationUnitTree unit, Set<String> names, Set<String> found) {
        var matched = new boolean[1];
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                var supertypes = new ArrayList<Tree>(tree.getImplementsClause());
                if (tree.getExtendsClause() != null) {
                    supertypes.add(tree.getExtendsClause());
                }
                for (var supertype : supertypes) {
                    if (names.contains(lastName(supertype))) {
                        matched[0] = true;
                        if (!tree.getSimpleName().isEmpty()) {
                            found.add(tree.getSimpleName().toString());
                        }
                    }
                }
                return super.visitClass(tree, unused);
            }

            @Override
            public Void visitNewClass(NewClassTree tree, Void unused) {
                if ((tree.getClassBody() != null) && names.contains(lastName(tree.getIdentifier()))) {
                    matched[0] = true;
                }
                return super.visitNewClass(tree, unused);
            }
        }.scan(unit, null);
        return matched[0];
    }

    /**
     * Whether a file declares, inside a method, an initializer or a field's value, a class that javac makes an element
     * for only when it analyses the code there: an anonymous class made from one of {@code names}, or a local class
     * whose supertypes, as written, include one of them, or any local class when {@code anyLocal}. Classes declared as
     * members are known without analysing any code.
     */
    static boolean declaresInCode(CompilationUnitTree unit, Set<String> names, boolean anyLocal) {
        var matched = new boolean[1];
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                var parent = getCurrentPath().getParentPath().getLeaf();
                var local = !tree.getSimpleName().isEmpty() && !(parent instanceof ClassTree) && !(parent instanceof CompilationUnitTree);
                if (local) {
                    var supertypes = new ArrayList<Tree>(tree.getImplementsClause());
                    if (tree.getExtendsClause() != null) {
                        supertypes.add(tree.getExtendsClause());
                    }
                    if (anyLocal || supertypes.stream().anyMatch(supertype -> names.contains(lastName(supertype)))) {
                        matched[0] = true;
                    }
                }
                return super.visitClass(tree, unused);
            }

            @Override
            public Void visitNewClass(NewClassTree tree, Void unused) {
                if ((tree.getClassBody() != null) && names.contains(lastName(tree.getIdentifier()))) {
                    matched[0] = true;
                }
                return super.visitNewClass(tree, unused);
            }
        }.scan(unit, null);
        return matched[0];
    }

    /**
     * The simple name a type is written with: {@code List} for {@code java.util.List<String>}; empty for anything else.
     */
    static String lastName(Tree type) {
        return switch (type) {
            case IdentifierTree identifier -> identifier.getName().toString();
            case MemberSelectTree select -> select.getIdentifier().toString();
            case ParameterizedTypeTree generic -> lastName(generic.getType());
            case AnnotatedTypeTree annotated -> lastName(annotated.getUnderlyingType());
            case null, default -> "";
        };
    }
}
