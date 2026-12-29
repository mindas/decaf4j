package decaf4j.analysis;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;

/**
 * Pieces of Java source the refactorings write and read: lines and their indentation, code compared regardless of
 * spacing, names suggested for what is extracted, and types written as the file can name them.
 */
final class Snippets {

    private Snippets() {
    }

    /**
     * Where the line holding {@code offset} starts.
     */
    static int lineStart(String source, int offset) {
        var at = Math.min(offset, source.length());
        while ((at > 0) && (source.charAt(at - 1) != '\n')) {
            at--;
        }
        return at;
    }

    /**
     * Where the line holding {@code offset} ends, before its line break.
     */
    static int lineEnd(String source, int offset) {
        var at = offset;
        while ((at < source.length()) && (source.charAt(at) != '\n') && (source.charAt(at) != '\r')) {
            at++;
        }
        return at;
    }

    /**
     * The spaces and tabs the line holding {@code offset} starts with.
     */
    static String indentAt(String source, int offset) {
        var start = lineStart(source, offset);
        var end = start;
        while ((end < source.length()) && ((source.charAt(end) == ' ') || (source.charAt(end) == '\t'))) {
            end++;
        }
        return source.substring(start, end);
    }

    /**
     * One level of indentation in the file: a tab when its lines are indented with tabs, else the fewest spaces a line is
     * indented by, four when no line is.
     */
    static String indentUnit(String source) {
        var fewest = Integer.MAX_VALUE;
        for (var line : source.split("\n")) {
            if (line.startsWith("\t")) {
                return "\t";
            }
            var spaces = 0;
            while ((spaces < line.length()) && (line.charAt(spaces) == ' ')) {
                spaces++;
            }
            if ((spaces > 0) && (spaces < line.length()) && (line.charAt(spaces) != '*')) {
                fewest = Math.min(fewest, spaces);
            }
        }
        return " ".repeat((fewest == Integer.MAX_VALUE) ? 4 : fewest);
    }

    /**
     * Lines of code moved to another indentation: {@code sharedFrom}, the indentation they share, taken off each line
     * and {@code indent} put on (blank lines stay blank; a line indented less loses all its indentation).
     */
    static String reindent(String code, String sharedFrom, String indent) {
        var lines = code.split("\n", -1);
        var result = new ArrayList<String>();
        for (var line : lines) {
            if (line.isBlank()) {
                result.add("");
            } else if (line.startsWith(sharedFrom)) {
                result.add(indent + line.substring(sharedFrom.length()));
            } else {
                result.add(indent + line.stripLeading());
            }
        }
        return String.join("\n", result);
    }

    /**
     * Code without the spaces and line breaks outside its string and character literals and comments, to tell whether
     * two pieces of code are the same code.
     */
    static String normalized(String code) {
        var result = new StringBuilder();
        var quote = 0;
        for (var i = 0; i < code.length(); i++) {
            var c = code.charAt(i);
            if (quote != 0) {
                result.append(c);
                if (c == '\\') {
                    if (i + 1 < code.length()) {
                        result.append(code.charAt(++i));
                    }
                } else if (c == quote) {
                    quote = 0;
                }
            } else if ((c == '"') || (c == '\'')) {
                quote = c;
                result.append(c);
            } else if (!Character.isWhitespace(c)) {
                result.append(c);
            }
        }
        return result.toString();
    }

    /**
     * A name for what an expression gives: from the method it calls ({@code getPrice()} gives {@code price}), the class
     * it makes, the field or variable it reads, else from its type; not one of {@code taken}, which a number after it
     * avoids.
     */
    static String suggestName(TreePath expression, TypeMirror type, Set<String> taken) {
        var base = fromExpression(expression.getLeaf());
        if (base == null) {
            base = fromType(type);
        }
        return unique(base, taken);
    }

    /**
     * {@code base}, or with a number after it, so that it is not one of {@code taken} nor a keyword.
     */
    static String unique(String base, Set<String> taken) {
        var name = base;
        if (SourceVersion.isKeyword(name)) {
            name = "a" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        }
        var candidate = name;
        for (var number = 2; taken.contains(candidate); number++) {
            candidate = name + number;
        }
        return candidate;
    }

    /**
     * A name as a constant's: {@code unitPrice} gives {@code UNIT_PRICE}.
     */
    static String constantName(String name) {
        var result = new StringBuilder();
        for (var i = 0; i < name.length(); i++) {
            var c = name.charAt(i);
            if (Character.isUpperCase(c) && (i > 0) && !Character.isUpperCase(name.charAt(i - 1))) {
                result.append('_');
            }
            result.append(Character.toUpperCase(c));
        }
        return result.toString();
    }

    private static String fromExpression(Tree tree) {
        return switch (tree) {
            case MethodInvocationTree call -> {
                var name = switch (call.getMethodSelect()) {
                    case IdentifierTree identifier -> identifier.getName().toString();
                    case MemberSelectTree select -> select.getIdentifier().toString();
                    default -> null;
                };
                yield (name == null) ? null : withoutPrefix(name);
            }
            case NewClassTree created -> {
                var named = created.getIdentifier().toString();
                var plain = named.replaceAll("<.*", "");
                yield decapitalize(plain.substring(plain.lastIndexOf('.') + 1));
            }
            case IdentifierTree identifier -> identifier.getName().toString();
            case MemberSelectTree select -> select.getIdentifier().toString();
            case LiteralTree _ -> null;
            default -> null;
        };
    }

    /**
     * A getter's name without {@code get}, {@code is} or {@code has}; other names as they are.
     */
    private static String withoutPrefix(String name) {
        for (var prefix : List.of("get", "is", "has")) {
            if ((name.length() > prefix.length()) && name.startsWith(prefix) && Character.isUpperCase(name.charAt(prefix.length()))) {
                return decapitalize(name.substring(prefix.length()));
            }
        }
        return name;
    }

    private static String fromType(TypeMirror type) {
        if (type == null) {
            return "value";
        }
        return switch (type.getKind()) {
            case BOOLEAN -> "b";
            case BYTE -> "b";
            case CHAR -> "c";
            case SHORT -> "s";
            case INT -> "i";
            case LONG -> "l";
            case FLOAT -> "v";
            case DOUBLE -> "v";
            case ARRAY -> fromType(((ArrayType) type).getComponentType()) + "s";
            case DECLARED -> {
                var name = ((DeclaredType) type).asElement().getSimpleName().toString();
                yield name.equals("String") ? "s" : decapitalize(name);
            }
            default -> "value";
        };
    }

    /**
     * A class's name as a variable's: {@code Shop} gives {@code shop}, {@code URL} gives {@code url}.
     */
    static String decapitalize(String name) {
        if (name.isEmpty()) {
            return "value";
        }
        var upper = 0;
        while ((upper < name.length()) && Character.isUpperCase(name.charAt(upper))) {
            upper++;
        }
        if (upper == name.length()) {
            return name.toLowerCase(Locale.ROOT);
        }
        if (upper > 1) {
            return name.substring(0, upper - 1).toLowerCase(Locale.ROOT) + name.substring(upper - 1);
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * Writes types as a file can name them: by their simple names where the file already can, or where an import added
     * for them lets it (the imports to add are kept), else by their qualified names.
     */
    static final class TypeNames {

        private final String packageName;
        private final Set<String> imported = new TreeSet<>();
        private final Set<String> simpleNames = new HashSet<>();
        private final Set<String> declared = new HashSet<>();
        private final Set<String> added = new TreeSet<>();
        private final Set<String> used = new TreeSet<>();

        TypeNames(CompilationUnitTree unit) {
            packageName = (unit.getPackageName() == null) ? "" : unit.getPackageName().toString();
            for (ImportTree each : unit.getImports()) {
                if (!each.isStatic()) {
                    var name = each.getQualifiedIdentifier().toString();
                    imported.add(name);
                    simpleNames.add(name.substring(name.lastIndexOf('.') + 1));
                }
            }
            for (var type : unit.getTypeDecls()) {
                if (type instanceof ClassTree declaredType) {
                    declared.add(declaredType.getSimpleName().toString());
                }
            }
        }

        /**
         * A type as source: {@code List<String>}, {@code int[]}, a capture or wildcard as its bound.
         */
        String of(TypeMirror type) {
            return switch (type.getKind()) {
                case BOOLEAN, BYTE, CHAR, SHORT, INT, LONG, FLOAT, DOUBLE, VOID -> type.toString();
                case ARRAY -> of(((ArrayType) type).getComponentType()) + "[]";
                case TYPEVAR -> {
                    var variable = (TypeVariable) type;
                    var name = variable.asElement().getSimpleName().toString();
                    // A capture of a wildcard has no name of its own.
                    yield name.startsWith("capture#") ? of(variable.getUpperBound()) : name;
                }
                case WILDCARD -> {
                    var wildcard = (WildcardType) type;
                    if (wildcard.getExtendsBound() != null) {
                        yield "? extends " + of(wildcard.getExtendsBound());
                    }
                    yield (wildcard.getSuperBound() != null) ? "? super " + of(wildcard.getSuperBound()) : "?";
                }
                case INTERSECTION -> of(((IntersectionType) type).getBounds().getFirst());
                case DECLARED -> declaredType((DeclaredType) type);
                default -> "Object";
            };
        }

        private String declaredType(DeclaredType type) {
            var element = (TypeElement) type.asElement();
            if (element.getSimpleName().isEmpty()) {
                // An anonymous class: its supertype.
                var interfaces = element.getInterfaces();
                return interfaces.isEmpty() ? of(element.getSuperclass()) : of(interfaces.getFirst());
            }
            var name = named(element);
            var arguments = type.getTypeArguments();
            if (arguments.isEmpty()) {
                return name;
            }
            var written = new ArrayList<String>();
            for (var argument : arguments) {
                written.add(of(argument));
            }
            return name + "<" + String.join(", ", written) + ">";
        }

        /**
         * A class's name: its outermost class by its simple name where the file can name it so, with an import if one
         * is needed, and the classes nested in it after a dot.
         */
        private String named(TypeElement element) {
            var outer = element;
            var nesting = new ArrayList<String>();
            while (outer.getEnclosingElement() instanceof TypeElement enclosing) {
                nesting.addFirst(outer.getSimpleName().toString());
                outer = enclosing;
            }
            if (outer.getEnclosingElement() instanceof PackageElement) {
                var simple = outer.getSimpleName().toString();
                var qualified = outer.getQualifiedName().toString();
                var pkg = ((PackageElement) outer.getEnclosingElement()).getQualifiedName().toString();
                used.add(qualified);
                String first;
                if (pkg.equals("java.lang") || pkg.equals(packageName) || imported.contains(qualified) || added.contains(qualified)) {
                    first = (declared.contains(simple) && !pkg.equals(packageName)) ? qualified : simple;
                } else if (!simpleNames.contains(simple) && !declared.contains(simple)) {
                    added.add(qualified);
                    simpleNames.add(simple);
                    first = simple;
                } else {
                    first = qualified;
                }
                nesting.addFirst(first);
                return String.join(".", nesting);
            }
            return element.getSimpleName().toString();
        }

        /**
         * Inserts the imports the types written need, which the file does not have, where its imports go.
         */
        void addImports(TextEdits edits) {
            Snippets.addImports(edits, added);
        }

        Set<String> added() {
            return added;
        }

        /**
         * The outermost classes of all the types written, by their qualified names, imported already or not.
         */
        Set<String> used() {
            return used;
        }
    }

    /**
     * Inserts imports of {@code qualifiedNames} where a file's imports go: after its last import, or after its package
     * declaration.
     */
    static void addImports(TextEdits edits, Collection<String> qualifiedNames) {
        if (qualifiedNames.isEmpty()) {
            return;
        }
        var source = edits.text();
        var lines = List.of(source.split("\n", -1));
        var spot = Completions.ImportSpot.in(lines);
        var offset = 0;
        for (var i = 0; i < Math.min(spot.line(), lines.size()); i++) {
            offset += lines.get(i).length() + 1;
        }
        offset = Math.min(offset, source.length());
        var text = new StringBuilder();
        if (spot.blankBefore()) {
            text.append('\n');
        }
        for (var name : qualifiedNames) {
            text.append("import ").append(name).append(";\n");
        }
        if (spot.blankAfter()) {
            text.append('\n');
        }
        edits.insert(offset, text.toString());
    }

    /**
     * The names declared anywhere in {@code tree}: its variables, so that a new one is not named as one of them.
     */
    static Set<String> declaredNames(Tree tree) {
        var names = new HashSet<String>();
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitVariable(VariableTree variable, Void unused) {
                names.add(variable.getName().toString());
                return super.visitVariable(variable, unused);
            }
        }.scan(tree, null);
        return names;
    }

    static boolean isPrimitive(TypeMirror type) {
        return type.getKind().isPrimitive();
    }

    static boolean isVoidOrError(TypeMirror type) {
        return (type == null) || (type.getKind() == TypeKind.VOID) || (type.getKind() == TypeKind.ERROR) ||
            (type.getKind() == TypeKind.PACKAGE) || (type.getKind() == TypeKind.NONE) || (type.getKind() == TypeKind.EXECUTABLE);
    }
}
