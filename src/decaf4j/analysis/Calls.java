package decaf4j.analysis;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ErroneousTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.analysis.ParameterInfo.Choice;
import decaf4j.analysis.ParameterInfo.Parameter;
import decaf4j.models.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.util.ElementFilter;

/**
 * Finds the methods or constructors a call being typed may be of, by a placeholder put in place of the argument the caret
 * is in, as code completion does: every accessible overload, those its other arguments fit first.
 */
final class Calls {

    /**
     * What javac says of an argument whose type it cannot tell.
     */
    private static final Set<TypeKind> UNKNOWN = EnumSet.of(TypeKind.ERROR, TypeKind.NONE, TypeKind.OTHER);

    private final JavaAnalyzer.Context context;
    private final Documenter documenter;
    private final SourceDocs sources;

    Calls(JavaAnalyzer.Context context, SourceDocs sources) {
        this.context = context;
        this.sources = sources;
        documenter = new Documenter(context, sources);
    }

    /**
     * The text javac is given: that of a file with a placeholder for the argument at the caret, and the call closed when it
     * is not yet.
     */
    static String prepare(String text, CallSite call, int offset) {
        var before = text.substring(0, call.argumentStart()) + " " + JavaCompletion.PLACEHOLDER;
        if (call.close() >= 0) {
            return before + text.substring(call.argumentEnd());
        }
        var at = Math.min(offset, text.length());
        while ((at < text.length()) && Character.isJavaIdentifierPart(text.charAt(at))) {
            at++;
        }
        var lineEnd = text.indexOf('\n', at);
        var rest = text.substring(at, (lineEnd < 0) ? text.length() : lineEnd);
        return before + ")" + (rest.isBlank() ? ";" : "") + text.substring(at);
    }

    /**
     * What the call around the placeholder can take; null when it is no call javac knows a method for.
     */
    ParameterInfo find(CompilationUnitTree unit, Pos open, CallSite site) {
        var made = choices(unit, site);
        return made.isEmpty() ? null : new ParameterInfo(open, site.index(), made.stream().map(Made::choice).toList());
    }

    /**
     * The method the call around the placeholder is most likely of; null when javac knows none.
     */
    ExecutableElement likeliest(CompilationUnitTree unit, CallSite site) {
        var made = choices(unit, site);
        return made.isEmpty() ? null : made.getFirst().method();
    }

    private value record Made(Choice choice, ExecutableElement method) {
    }

    private List<Made> choices(CompilationUnitTree unit, CallSite site) {
        var placeholder = placeholder(unit);
        for (var at = placeholder; at != null; at = at.getParentPath()) {
            var parent = at.getParentPath();
            if (parent == null) {
                return List.of();
            }
            var argument = at.getLeaf();
            if ((parent.getLeaf() instanceof MethodInvocationTree call) && call.getArguments().contains(argument)) {
                return choices(methods(parent, call), call.getArguments(), parent, site);
            }
            if ((parent.getLeaf() instanceof NewClassTree creation) && creation.getArguments().contains(argument)) {
                return choices(constructors(parent, creation), creation.getArguments(), parent, site);
            }
        }
        return List.of();
    }

    private static TreePath placeholder(CompilationUnitTree unit) {
        var found = new TreePath[1];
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
                if (tree.getName().contentEquals(JavaCompletion.PLACEHOLDER)) {
                    found[0] = getCurrentPath();
                }
                return null;
            }
        }.scan(unit, null);
        return found[0];
    }

    /**
     * A method or constructor a call may be of, and the type it is a member of there, which gives its type variables
     * their arguments; null where that is not known.
     */
    private value record Candidate(ExecutableElement method, DeclaredType owner) {
    }

    private List<Candidate> methods(TreePath path, MethodInvocationTree call) {
        var select = call.getMethodSelect();
        var selectPath = new TreePath(path, select);
        if (select instanceof MemberSelectTree member) {
            var name = member.getIdentifier().toString();
            var receiverPath = new TreePath(selectPath, member.getExpression());
            if (name.equals("super")) {
                return List.of();
            }
            var element = context.trees.getElement(receiverPath);
            if (element instanceof TypeElement type) {
                var isSuper = (member.getExpression() instanceof MemberSelectTree inner) && inner.getIdentifier().contentEquals("super");
                return named(path, (DeclaredType) type.asType(), name, !isSuper);
            }
            var found = new ArrayList<Candidate>();
            for (var type : classes(context.trees.getTypeMirror(receiverPath))) {
                found.addAll(named(path, type, name, false));
            }
            return found;
        }
        if (!(select instanceof IdentifierTree identifier)) {
            return List.of();
        }
        var scope = context.trees.getScope(path);
        var enclosing = scope.getEnclosingClass();
        var name = identifier.getName().toString();
        if (name.equals("this") || name.equals("super")) {
            if (enclosing == null) {
                return List.of();
            }
            var type = name.equals("this") ? enclosing.asType() : enclosing.getSuperclass();
            return (type instanceof DeclaredType declared) ? constructorsOf(path, declared) : List.of();
        }
        for (Element at = enclosing; at != null; at = at.getEnclosingElement()) {
            if ((at instanceof TypeElement type) && (type.asType() instanceof DeclaredType declared)) {
                // The innermost class with a method of the name hides those outside it.
                var found = named(path, declared, name, false);
                if (!found.isEmpty()) {
                    return found;
                }
            }
        }
        return imported(path, name);
    }

    /**
     * The static methods of a name the file imports.
     */
    private List<Candidate> imported(TreePath path, String name) {
        var found = new ArrayList<Candidate>();
        for (var each : path.getCompilationUnit().getImports()) {
            var imported = each.getQualifiedIdentifier().toString();
            var dot = imported.lastIndexOf('.');
            var member = imported.substring(dot + 1);
            if (each.isStatic() && (member.equals(name) || member.equals("*"))) {
                var type = context.elements.getTypeElement(imported.substring(0, dot));
                if ((type != null) && (type.asType() instanceof DeclaredType declared)) {
                    found.addAll(named(path, declared, name, true));
                }
            }
        }
        return found;
    }

    /**
     * The methods of a name a type has, its own and inherited, that the place can access; only static ones with
     * {@code statics}.
     */
    private List<Candidate> named(TreePath path, DeclaredType type, String name, boolean statics) {
        var scope = context.trees.getScope(path);
        var found = new ArrayList<Candidate>();
        for (var method : ElementFilter.methodsIn(context.elements.getAllMembers((TypeElement) type.asElement()))) {
            var fits = !statics || method.getModifiers().contains(Modifier.STATIC);
            if (fits && method.getSimpleName().contentEquals(name) && context.trees.isAccessible(scope, method, type)) {
                found.add(new Candidate(method, type));
            }
        }
        return found;
    }

    private List<DeclaredType> classes(TypeMirror type) {
        return switch (type) {
            case DeclaredType declared when declared.asElement() instanceof TypeElement -> List.of(declared);
            case TypeVariable variable -> classes(variable.getUpperBound());
            case IntersectionType both -> both.getBounds().stream().flatMap(bound -> classes(bound).stream()).toList();
            case ArrayType _ -> List.of((DeclaredType) context.elements.getTypeElement("java.lang.Object").asType());
            case null, default -> List.of();
        };
    }

    private List<Candidate> constructors(TreePath path, NewClassTree creation) {
        var named = new TreePath(path, creation.getIdentifier());
        if ((creation.getIdentifier() instanceof ParameterizedTypeTree diamond) && diamond.getTypeArguments().isEmpty()) {
            // Its type arguments follow from the ones being typed: shown by its own type variables.
            named = new TreePath(named, diamond.getType());
        }
        var type = context.trees.getTypeMirror(named);
        if ((type == null) || (type.getKind() == TypeKind.ERROR) || (named.getLeaf() != creation.getIdentifier())) {
            var element = context.trees.getElement(named);
            type = (element instanceof TypeElement) ? element.asType() : type;
        }
        if (!(type instanceof DeclaredType declared) || (declared.asElement().getKind() == ElementKind.INTERFACE)) {
            return List.of();
        }
        return constructorsOf(path, declared);
    }

    private List<Candidate> constructorsOf(TreePath path, DeclaredType type) {
        var scope = context.trees.getScope(path);
        return ElementFilter.constructorsIn(type.asElement().getEnclosedElements()).stream()
            .filter(constructor -> context.trees.isAccessible(scope, constructor, type))
            .map(constructor -> new Candidate(constructor, type))
            .toList();
    }

    private List<Made> choices(List<Candidate> candidates, List<? extends ExpressionTree> arguments, TreePath call, CallSite site) {
        var choices = new ArrayList<Made>();
        Set<String> seen = new LinkedHashSet<>();
        for (var candidate : candidates) {
            var choice = choice(candidate, arguments, call, site.index());
            if (seen.add(choice.parameters().stream().map(Parameter::type).toList().toString())) {
                choices.add(new Made(choice, candidate.method()));
            }
        }
        choices.sort(Comparator.comparing((Made made) -> !made.choice().fits())
            .thenComparing(made -> made.choice().deprecated())
            .thenComparing(made -> made.choice().varargs())
            .thenComparing(made -> made.choice().parameters().size()));
        return choices;
    }

    private Choice choice(Candidate candidate, List<? extends ExpressionTree> arguments, TreePath call, int index) {
        var method = candidate.method();
        var type = memberType(candidate);
        var types = (type == null) ?
            method.getParameters().stream().map(Element::asType).toList() :
            List.<TypeMirror>copyOf(type.getParameterTypes());
        var names = sources.parameterNames(method);
        var renderer = method.getParameters().isEmpty() ? null : documenter.renderer(method);
        var parameters = new ArrayList<Parameter>();
        for (var i = 0; i < types.size(); i++) {
            var shown = JavaAnalyzer.simple(types.get(i));
            if (method.isVarArgs() && (i == types.size() - 1) && shown.endsWith("[]")) {
                shown = shown.substring(0, shown.length() - 2) + "...";
            }
            parameters.add(new Parameter(shown, names.get(i), (renderer == null) ? null : renderer.parameter(i)));
        }
        var constructor = method.getKind() == ElementKind.CONSTRUCTOR;
        var result = (type == null) ? method.getReturnType() : type.getReturnType();
        return new Choice(
            (constructor ? method.getEnclosingElement() : method).getSimpleName().toString(),
            parameters,
            constructor ? "" : JavaAnalyzer.simple(result),
            method.isVarArgs(),
            fits(types, method.isVarArgs(), arguments, call, index),
            context.elements.isDeprecated(method)
        );
    }

    private ExecutableType memberType(Candidate candidate) {
        try {
            return (context.types.asMemberOf(candidate.owner(), candidate.method()) instanceof ExecutableType type) ? type : null;
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    /**
     * Whether the arguments but the caret's fit a method's parameters, and it has one for each.
     */
    private boolean fits(List<TypeMirror> types, boolean varargs, List<? extends ExpressionTree> arguments, TreePath call, int index) {
        // The only argument may not be one yet, in a call of a method that takes none.
        if ((arguments.size() > types.size()) && !varargs && (arguments.size() > 1)) {
            return false;
        }
        for (var i = 0; i < arguments.size(); i++) {
            if (i == index) {
                continue;
            }
            var last = varargs && (i >= types.size() - 1);
            var wanted = types.get(last ? types.size() - 1 : i);
            var given = arguments.get(i);
            var ok = accepts(wanted, given, call) ||
                (last && (wanted instanceof ArrayType array) && accepts(array.getComponentType(), given, call));
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private boolean accepts(TypeMirror wanted, ExpressionTree given, TreePath call) {
        if ((given instanceof LambdaExpressionTree) || (given instanceof MemberReferenceTree)) {
            // Their type is what the method makes it; only an interface can be it.
            var isInterface = (wanted instanceof DeclaredType declared) && declared.asElement().getKind().isInterface();
            return isInterface || (wanted instanceof TypeVariable);
        }
        var type = context.trees.getTypeMirror(new TreePath(call, given));
        if ((type == null) || UNKNOWN.contains(type.getKind())) {
            return true;
        }
        if ((type.getKind() == TypeKind.VOID) || (type.getKind() == TypeKind.EXECUTABLE) || (type.getKind() == TypeKind.PACKAGE)) {
            return type.getKind() == TypeKind.EXECUTABLE;
        }
        if (type.getKind() == TypeKind.NULL) {
            return !wanted.getKind().isPrimitive();
        }
        // Without type arguments: what a method's own type variables stand for is not known yet.
        return context.types.isAssignable(context.types.erasure(type), context.types.erasure(wanted));
    }
}
