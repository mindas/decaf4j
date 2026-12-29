package decaf4j.analysis;

import com.sun.source.doctree.DocCommentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.DocTrees;
import com.sun.source.util.TreePath;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;

/**
 * Where declarations are in their sources, for what a class file does not say: their documentation and their parameters'
 * names. A declaration javac read from a source file is there already; that of a project's class read from its signatures,
 * or of a library's or the JDK's, is found in the file that declares its top-level class, which is parsed, not analysed.
 *
 * <p>Identity class: it keeps what it parsed for one question.
 */
final class SourceDocs {

    /**
     * Parses a file alone.
     */
    interface Parser {

        /**
         * The file's tree and the trees utilities of the task that parsed it.
         */
        Parsed parse(String name, String text) throws IOException;
    }

    value record Parsed(DocTrees trees, CompilationUnitTree unit) {
    }

    /**
     * A declaration in its source.
     */
    value record Found(DocTrees trees, TreePath path) {

        /**
         * Its documentation comment, or null.
         */
        DocCommentTree comment() {
            return trees.getDocCommentTree(path);
        }

        CompilationUnitTree unit() {
            return path.getCompilationUnit();
        }
    }

    private final JavaAnalyzer.Context context;
    private final Map<String, String> open;
    private final SourceLookup libraries;
    private final Parser parser;

    /**
     * The files parsed, by the qualified name of their top-level class; null for one without a source.
     */
    private final Map<String, Parsed> parsed = new HashMap<>();

    /**
     * Looks for declarations {@code context} knows; {@code open} has the text of files open in the editor, by path.
     */
    SourceDocs(JavaAnalyzer.Context context, Map<String, String> open, SourceLookup libraries, Parser parser) {
        this.context = context;
        this.open = open;
        this.libraries = libraries;
        this.parser = parser;
    }

    /**
     * A type, a method, a constructor or a field in its source; null when its source is not to be had or does not have
     * it, as a constructor nobody wrote.
     */
    Found find(Element element) {
        var here = context.trees.getPath(element);
        if ((here != null) && (here.getCompilationUnit() != null)) {
            return new Found((DocTrees) context.trees, here);
        }
        var types = new ArrayDeque<TypeElement>();
        for (var at = element; (at != null) && (at.getKind() != ElementKind.PACKAGE); at = at.getEnclosingElement()) {
            if (at instanceof TypeElement type) {
                types.push(type);
            }
        }
        if (types.isEmpty()) {
            return null;
        }
        var file = file(types.peek());
        if (file == null) {
            return null;
        }
        var path = new TreePath(file.unit());
        for (var type : types) {
            path = child(path, type.getSimpleName().toString());
            if (path == null) {
                return null;
            }
        }
        if (element instanceof TypeElement) {
            return new Found(file.trees(), path);
        }
        var member = member((ClassTree) path.getLeaf(), element);
        return (member == null) ? null : new Found(file.trees(), new TreePath(path, member));
    }

    private Parsed file(TypeElement top) {
        var name = top.getQualifiedName().toString();
        if (!parsed.containsKey(name)) {
            parsed.put(name, parse(top, name));
        }
        return parsed.get(name);
    }

    private Parsed parse(TypeElement top, String name) {
        String text = null;
        if (context.declaration(top) instanceof Declaration.InSource(var file, _, _)) {
            text = open.getOrDefault(file.toString(), JavaAnalyzer.read(file));
        }
        if (text == null) {
            text = libraries.source(name);
        }
        if (text == null) {
            return null;
        }
        try {
            return parser.parse(name.replace('.', '/') + ".java", text);
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    private static TreePath child(TreePath parent, String name) {
        List<? extends Tree> members = switch (parent.getLeaf()) {
            case CompilationUnitTree unit -> unit.getTypeDecls();
            case ClassTree type -> type.getMembers();
            default -> List.of();
        };
        for (var member : members) {
            if ((member instanceof ClassTree type) && type.getSimpleName().contentEquals(name)) {
                return new TreePath(parent, member);
            }
        }
        return null;
    }

    private static Tree member(ClassTree type, Element element) {
        if (!(element instanceof ExecutableElement method)) {
            return find(type, element.getSimpleName().toString());
        }
        var named = new ArrayList<MethodTree>();
        for (var member : type.getMembers()) {
            var sameName = (member instanceof MethodTree tree) && tree.getName().contentEquals(method.getSimpleName());
            if (sameName && (((MethodTree) member).getParameters().size() == method.getParameters().size())) {
                named.add((MethodTree) member);
            }
        }
        if (named.size() == 1) {
            return named.getFirst();
        }
        var wanted = types(method);
        for (var each : named) {
            if (types(each).equals(wanted)) {
                return each;
            }
        }
        return named.isEmpty() ? null : named.getFirst();
    }

    /**
     * A field by its name as text, as names of two javac tasks are never equal.
     */
    private static Tree find(ClassTree type, String name) {
        for (var member : type.getMembers()) {
            if ((member instanceof VariableTree variable) && variable.getName().contentEquals(name)) {
                return member;
            }
        }
        return null;
    }

    /**
     * A method's parameter types in short, without type arguments, to tell overloads apart.
     */
    static List<String> types(ExecutableElement method) {
        return method.getParameters().stream().map(parameter -> plain(parameter.asType().toString())).toList();
    }

    private static List<String> types(MethodTree method) {
        return method.getParameters().stream().map(parameter -> plain(parameter.getType().toString())).toList();
    }

    /**
     * A type as written, without annotations, type arguments and packages.
     */
    static String plain(String type) {
        var text = new StringBuilder();
        var depth = 0;
        for (var c : type.toCharArray()) {
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (depth == 0) {
                text.append(c);
            }
        }
        return text.toString()
            .replaceAll("@[\\w.]+(?:\\([^)]*\\))?", "")
            .replace("...", "[]")
            .replaceAll("\\s+", "")
            .replaceAll("(?:[\\w$]+\\.)+([\\w$]+)", "$1");
    }

    /**
     * The names of a method's parameters: as its class file or source has them, or, for a class file compiled without
     * them, as its source does; empty where neither says.
     */
    List<String> parameterNames(ExecutableElement method) {
        var names = new ArrayList<String>();
        for (var parameter : method.getParameters()) {
            names.add(parameter.getSimpleName().toString());
        }
        if (names.stream().noneMatch(name -> JavaCompletion.UNNAMED.matcher(name).matches())) {
            return names;
        }
        var found = find(method);
        if ((found != null) && (found.path().getLeaf() instanceof MethodTree tree)) {
            return tree.getParameters().stream().map(parameter -> parameter.getName().toString()).toList();
        }
        return names.stream().map(name -> JavaCompletion.UNNAMED.matcher(name).matches() ? "" : name).toList();
    }
}
