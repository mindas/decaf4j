package decaf4j.analysis;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;

/**
 * Puts whole methods and constructors into a class, a blank line between them and what is around them, and writes the
 * parts of their code that go by a type.
 */
final class MemberWriter {

    private final JavaAnalyzer.Context context;
    private final CompilationUnitTree unit;
    private final String source;

    MemberWriter(JavaAnalyzer.Batch batch, CompilationUnitTree unit) {
        context = batch.context;
        this.unit = unit;
        source = batch.text(unit);
    }

    /**
     * What a method that has nothing to give yet returns: {@code 0}, {@code false} or {@code null}; null for a method that
     * returns nothing.
     */
    static String defaultValue(TypeMirror type) {
        return switch (type.getKind()) {
            case VOID -> null;
            case BOOLEAN -> "false";
            case BYTE, SHORT, INT, LONG, CHAR, FLOAT, DOUBLE -> "0";
            default -> "null";
        };
    }

    /**
     * Inserts members, each written without indentation but its own, into a class near an offset: after the member that is
     * there, or, between members, after the one before; at the end of the class when the offset is after it. One level of
     * indentation inside a member is {@link Snippets#indentUnit}'s.
     */
    void insert(TreePath type, int near, List<String> members, TextEdits edits) {
        var tree = (ClassTree) type.getLeaf();
        var open = open(type);
        var close = end(tree) - 1;
        var after = open + 1;
        var constants = -1;
        var next = close;
        var first = -1;
        for (var member : tree.getMembers()) {
            var start = start(member);
            if (start <= open) {
                // A constructor nobody wrote, or a record's component.
                continue;
            }
            if (isConstant(type, member)) {
                constants = end(member);
                after = constants;
                continue;
            }
            if (first < 0) {
                first = start;
            }
            if (start > near) {
                next = Extract.firstLineOf(context, unit, member, source);
                break;
            }
            after = end(member);
        }
        var separator = "";
        if ((constants >= 0) && (after == constants)) {
            var at = constants;
            while ((at < close) && (Character.isWhitespace(source.charAt(at)) || (source.charAt(at) == ','))) {
                at++;
            }
            if (source.charAt(at) == ';') {
                after = at + 1;
            } else {
                separator = ";";
            }
        }
        var classIndent = Snippets.indentAt(source, start(tree));
        var isFirst = after == open + 1;
        var indent = (first < 0) ? classIndent + Snippets.indentUnit(source) : Snippets.indentAt(source, first);
        var written = String.join("\n\n", members.stream().map(member -> Snippets.reindent(member, "", indent)).toList());
        var before = isFirst ? "\n" : separator + "\n\n";
        if (source.substring(after, next).isBlank()) {
            // Only space up to what follows, which is laid out anew.
            if (next == close) {
                edits.replace(after, next, before + written + "\n" + classIndent);
            } else {
                var lineStart = Snippets.lineStart(source, next);
                edits.replace(after, Math.max(after, lineStart), before + written + "\n\n");
            }
            return;
        }
        // A comment follows, on the line or below it: the members go after its line's end.
        var lineEnd = Math.min(Snippets.lineEnd(source, after), next);
        edits.insert(lineEnd, before + written + (isFirst ? "\n" : ""));
    }

    /**
     * Where the brace that opens a class's body is.
     */
    int open(TreePath type) {
        var tree = (ClassTree) type.getLeaf();
        var from = Math.max(start(tree), (int) context.positions.getEndPosition(tree.getModifiers()));
        var at = source.indexOf('{', Math.max(0, from));
        return (at < 0) ? Math.max(0, start(tree)) : at;
    }

    int start(Tree tree) {
        return (int) context.positions.getStartPosition(tree);
    }

    int end(Tree tree) {
        return (int) context.positions.getEndPosition(tree);
    }

    private boolean isConstant(TreePath type, Tree member) {
        var element = context.trees.getElement(new TreePath(type, member));
        return (element != null) && (element.getKind() == ElementKind.ENUM_CONSTANT);
    }

    /**
     * The innermost class around an offset, an anonymous one too; null when there is none.
     */
    TreePath classAt(int offset) {
        var found = new ArrayList<TreePath>();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                if ((start(tree) <= offset) && (offset <= end(tree))) {
                    found.add(getCurrentPath());
                }
                return super.visitClass(tree, unused);
            }
        }.scan(unit, null);
        return found.isEmpty() ? null : found.getLast();
    }

    /**
     * A type as another class can name it: a type variable that class does not have becomes what bounds it.
     */
    static TypeMirror visibleIn(TypeMirror type, TypeElement target, JavaAnalyzer.Context context) {
        if ((type == null) || !namesForeignVariable(type, target)) {
            return type;
        }
        return context.types.erasure(type);
    }

    private static boolean namesForeignVariable(TypeMirror type, TypeElement target) {
        return switch (type.getKind()) {
            case TYPEVAR -> {
                var variable = (TypeVariable) type;
                yield target.getTypeParameters().stream().noneMatch(own -> own.equals(variable.asElement()));
            }
            case ARRAY -> namesForeignVariable(((ArrayType) type).getComponentType(), target);
            case DECLARED -> ((DeclaredType) type).getTypeArguments().stream()
                .anyMatch(argument -> namesForeignVariable(argument, target));
            case WILDCARD -> {
                var wildcard = (WildcardType) type;
                var bound = (wildcard.getExtendsBound() != null) ? wildcard.getExtendsBound() : wildcard.getSuperBound();
                yield (bound != null) && namesForeignVariable(bound, target);
            }
            default -> false;
        };
    }

    static boolean isKnown(TypeMirror type) {
        return !Snippets.isVoidOrError(type) && (type.getKind() != TypeKind.NULL) && (type.getKind() != TypeKind.OTHER);
    }
}
