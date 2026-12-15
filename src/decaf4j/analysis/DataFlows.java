package decaf4j.analysis;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BindingPatternTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.InstanceOfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.PatternCaseLabelTree;
import com.sun.source.tree.PatternTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.SwitchExpressionTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.YieldTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import decaf4j.analysis.DataFlow.Direction;
import decaf4j.analysis.DataFlow.Place;
import decaf4j.models.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.Name;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;

/**
 * Works out the steps of data flow (see {@link DataFlow}) in one javac task's analysed files: what is at a place, which
 * name the files a step needs beyond those have in them, and the step itself.
 */
final value class DataFlows {

    /**
     * What a step starts from: a variable (where it is declared, or a name for it), a method (its declaration, or the
     * name a call uses), or the value of an expression.
     */
    private sealed interface Subject permits Variable, Method, Value {
    }

    private value record Variable(VariableElement variable, TreePath at) implements Subject {
    }

    private value record Method(ExecutableElement method, TreePath at) implements Subject {
    }

    private value record Value(TreePath expression) implements Subject {
    }

    private static final int DESCRIPTION_LENGTH = 60;

    private final JavaAnalyzer.Context context;
    private final List<CompilationUnitTree> units;

    DataFlows(JavaAnalyzer.Context context, List<CompilationUnitTree> units) {
        this.context = context;
        this.units = units;
    }

    /**
     * The step from what is between offsets of a file (an expression's, or a name's), or at an offset when they are the
     * same; null when nothing there has a data flow.
     */
    DataFlow step(CompilationUnitTree unit, int start, int end, Direction direction) {
        var subject = subject(unit, start, end, direction);
        if (subject == null) {
            return null;
        }
        var found = (direction == Direction.TO_HERE) ? sources(subject) : targets(subject);
        var places = new ArrayList<Place>(new LinkedHashSet<>(found.stream().filter(Objects::nonNull).toList()));
        places.sort(Comparator.comparing((Place place) -> place.file().toString())
            .thenComparing(Place::start, Comparator.comparingInt(Pos::line).thenComparingInt(Pos::column)));
        return new DataFlow(describe(subject), place(subject), places);
    }

    /**
     * The name that the files a step needs, besides this task's, have in them: the method's, for its calls or its
     * declaration; the field's, for where it is assigned or read; the record's, for its constructor's calls. Null when
     * the step needs only the file it starts in.
     */
    String searchWord(CompilationUnitTree unit, int start, int end, Direction direction) {
        var subject = subject(unit, start, end, direction);
        if (subject == null) {
            return null;
        }
        return switch (subject) {
            case Variable(var variable, _) -> variableWord(variable, direction);
            case Method(var method, _) -> (direction == Direction.TO_HERE) ? returnsWord(method) : callersWord(method);
            case Value(var path) -> (direction == Direction.TO_HERE) ? valueWordTo(path) : valueWordFrom(path);
        };
    }

    // ---- what is at a place ------------------------------------------------------------------------------------

    private Subject subject(CompilationUnitTree unit, int start, int end, Direction direction) {
        var path = locate(unit, start, end);
        if (path == null) {
            return null;
        }
        var leaf = path.getLeaf();
        var parentPath = path.getParentPath();
        var parent = (parentPath == null) ? null : parentPath.getLeaf();
        var element = element(path);
        if (element instanceof RecordComponentElement component) {
            element = field(component);
        }
        var toHere = direction == Direction.TO_HERE;
        switch (leaf) {
            case VariableTree _ -> {
                return (element instanceof VariableElement variable) ? new Variable(variable, path) : null;
            }
            case MethodTree _ -> {
                if ((element instanceof ExecutableElement method) && (method.getKind() == ElementKind.METHOD)) {
                    return new Method(method, path);
                }
                return null;
            }
            case IdentifierTree _, MemberSelectTree _ -> {
                if ((parent instanceof MethodInvocationTree call) && (call.getMethodSelect() == leaf)) {
                    if (!toHere) {
                        return new Value(parentPath);
                    }
                    return (element instanceof ExecutableElement method) ? new Method(method, path) : null;
                }
                if ((parent instanceof NewClassTree created) && (created.getIdentifier() == leaf)) {
                    return new Value(parentPath);
                }
                if (element instanceof VariableElement variable) {
                    return (toHere || written(path)) ? new Variable(variable, path) : new Value(path);
                }
                return null;
            }
            case MethodInvocationTree call -> {
                if (!toHere) {
                    return new Value(path);
                }
                var select = new TreePath(path, call.getMethodSelect());
                return (element(select) instanceof ExecutableElement method) ? new Method(method, select) : null;
            }
            case ExpressionTree _ -> {
                return new Value(path);
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * The tree between two offsets: the deepest expression that spans exactly them; else, or when they are the same,
     * what the name at the first refers to: its declaration where it is declared, else the deepest expression that
     * ends with the name.
     */
    private TreePath locate(CompilationUnitTree unit, int start, int end) {
        if (start < end) {
            var exact = deepest(unit, start, end, tree -> (tree instanceof ExpressionTree) &&
                (startOf(unit, tree) == start) &&
                (endOf(unit, tree) == end));
            if (exact != null) {
                return exact;
            }
        }
        JavaAnalyzer.NameUse found = null;
        for (var use : context.names(unit)) {
            if ((use.start() <= start) && (start <= use.end())) {
                found = use;
                if (start < use.end()) {
                    break;
                }
            }
        }
        if (found == null) {
            return null;
        }
        var use = found;
        if (use.declaring()) {
            var path = context.trees.getPath(use.element());
            return ((path != null) && (path.getCompilationUnit() == unit)) ? path : null;
        }
        return deepest(unit, use.start(), use.end(), tree -> (tree instanceof ExpressionTree) &&
            (endOf(unit, tree) == use.end()) &&
            (startOf(unit, tree) <= use.start()));
    }

    /**
     * The deepest tree of a file, among those that span the offsets, that {@code fits}.
     */
    private TreePath deepest(CompilationUnitTree unit, int start, int end, Predicate<Tree> fits) {
        var found = new ArrayList<Tree>();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void unused) {
                if (tree == null) {
                    return null;
                }
                var from = startOf(unit, tree);
                var to = endOf(unit, tree);
                if ((from >= 0) && (to >= 0) && ((from > start) || (to < end))) {
                    return null;
                }
                if (fits.test(tree)) {
                    found.add(tree);
                }
                return super.scan(tree, unused);
            }
        }.scan(unit, null);
        return found.isEmpty() ? null : TreePath.getPath(unit, found.getLast());
    }

    // ---- which files a step needs ------------------------------------------------------------------------------

    private String variableWord(VariableElement variable, Direction direction) {
        if (direction == Direction.TO_HERE) {
            if ((variable.getKind() == ElementKind.PARAMETER) &&
                (variable.getEnclosingElement() instanceof ExecutableElement method) &&
                (declaration(variable) instanceof TreePath path) &&
                (path.getParentPath().getLeaf() instanceof MethodTree)) {
                return callersWord(method);
            }
            if (componentField(variable)) {
                return variable.getEnclosingElement().getSimpleName().toString();
            }
        }
        var shared = componentField(variable) || !variable.getModifiers().contains(Modifier.PRIVATE);
        if ((variable.getKind() == ElementKind.FIELD) && shared) {
            return variable.getSimpleName().toString();
        }
        return null;
    }

    private String returnsWord(ExecutableElement method) {
        if (implicitAccessor(method)) {
            return method.getEnclosingElement().getSimpleName().toString();
        }
        return (declaration(method) != null) ? null : method.getSimpleName().toString();
    }

    private static String callersWord(ExecutableElement method) {
        if (method.getModifiers().contains(Modifier.PRIVATE)) {
            return null;
        }
        return (method.getKind() == ElementKind.CONSTRUCTOR)
            ? method.getEnclosingElement().getSimpleName().toString()
            : method.getSimpleName().toString();
    }

    private String valueWordTo(TreePath path) {
        var at = unwrapped(path);
        return switch (at.getLeaf()) {
            case IdentifierTree _, MemberSelectTree _ -> {
                yield (element(at) instanceof VariableElement variable) ? variableWord(variable, Direction.TO_HERE) : null;
            }
            case MethodInvocationTree call -> (invoked(at, call) instanceof ExecutableElement method) ? returnsWord(method) : null;
            default -> null;
        };
    }

    private String valueWordFrom(TreePath path) {
        var at = climbed(path);
        var parentPath = at.getParentPath();
        if (parentPath == null) {
            return null;
        }
        return switch (parentPath.getLeaf()) {
            case MethodInvocationTree call when call.getArguments().contains(at.getLeaf()) -> declaringWord(invoked(parentPath, call));
            case NewClassTree created when created.getArguments().contains(at.getLeaf()) -> declaringWord(element(parentPath));
            case ReturnTree _ -> (enclosingMethod(parentPath) instanceof ExecutableElement method) ? callersWord(method) : null;
            default -> null;
        };
    }

    /**
     * The name the file declaring a method has in it, when that file is not among this task's.
     */
    private String declaringWord(Element invoked) {
        if (!(invoked instanceof ExecutableElement method) || (declaration(method) != null)) {
            return null;
        }
        return (method.getKind() == ElementKind.CONSTRUCTOR)
            ? method.getEnclosingElement().getSimpleName().toString()
            : method.getSimpleName().toString();
    }

    // ---- to here -----------------------------------------------------------------------------------------------

    private List<Place> sources(Subject subject) {
        return switch (subject) {
            case Variable(var variable, _) -> variableSources(variable);
            case Method(var method, _) -> returns(method);
            case Value(var path) -> valueSources(path);
        };
    }

    /**
     * Where a variable's values come from: its initializer, the arguments for a parameter (a record's field takes its
     * constructor's), what an enhanced {@code for} or a pattern takes it from, and what is assigned to it.
     */
    private List<Place> variableSources(VariableElement variable) {
        var found = new ArrayList<Place>();
        var declared = declaration(variable);
        if ((declared != null) && (declared.getLeaf() instanceof VariableTree tree)) {
            if (tree.getInitializer() != null) {
                found.add(source(new TreePath(declared, tree.getInitializer())));
            }
            var parentPath = declared.getParentPath();
            switch (parentPath.getLeaf()) {
                case EnhancedForLoopTree loop when loop.getVariable() == tree -> {
                    found.add(source(new TreePath(parentPath, loop.getExpression())));
                }
                case BindingPatternTree _ -> {
                    var matched = matched(parentPath);
                    if (matched != null) {
                        found.add(source(matched));
                    }
                }
                case MethodTree _ when variable.getEnclosingElement() instanceof ExecutableElement method -> {
                    found.addAll(arguments(method, method.getParameters().indexOf(variable)));
                }
                default -> {
                }
            }
        }
        if (componentField(variable) && (variable.getEnclosingElement() instanceof TypeElement record)) {
            var canonical = ElementFilter.constructorsIn(record.getEnclosedElements()).stream()
                .filter(context.elements::isCanonicalConstructor)
                .findFirst()
                .orElse(null);
            var implicit = (canonical != null) &&
                ((context.elements.getOrigin(canonical) == Elements.Origin.MANDATED) || context.elements.isCompactConstructor(canonical));
            if (implicit) {
                var names = record.getRecordComponents().stream().map(component -> component.getSimpleName().toString()).toList();
                found.addAll(arguments(canonical, names.indexOf(variable.getSimpleName().toString())));
            }
        }
        for (var unit : units) {
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitAssignment(AssignmentTree tree, Void unused) {
                    if (variable.equals(element(new TreePath(getCurrentPath(), tree.getVariable())))) {
                        found.add(source(new TreePath(getCurrentPath(), tree.getExpression())));
                    }
                    return super.visitAssignment(tree, unused);
                }

                @Override
                public Void visitCompoundAssignment(CompoundAssignmentTree tree, Void unused) {
                    if (variable.equals(element(new TreePath(getCurrentPath(), tree.getVariable())))) {
                        found.add(source(new TreePath(getCurrentPath(), tree.getExpression())));
                    }
                    return super.visitCompoundAssignment(tree, unused);
                }
            }.scan(unit, null);
        }
        return found;
    }

    /**
     * The expression a pattern variable's {@code instanceof} or {@code switch} tests, from the pattern that declares
     * it.
     */
    private static TreePath matched(TreePath pattern) {
        var path = pattern;
        while (path != null) {
            switch (path.getLeaf()) {
                case PatternTree _, PatternCaseLabelTree _, CaseTree _ -> path = path.getParentPath();
                case InstanceOfTree test -> {
                    return new TreePath(path, test.getExpression());
                }
                case SwitchTree test -> {
                    return new TreePath(path, test.getExpression());
                }
                case SwitchExpressionTree test -> {
                    return new TreePath(path, test.getExpression());
                }
                default -> {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * The arguments that calls of a method (or of one it overrides) pass for one of its parameters; all those past the
     * last but one for varargs.
     */
    private List<Place> arguments(ExecutableElement method, int index) {
        var found = new ArrayList<Place>();
        if (index < 0) {
            return found;
        }
        var varargs = method.isVarArgs() && (index == method.getParameters().size() - 1);
        for (var call : calls(method)) {
            var arguments = switch (call.getLeaf()) {
                case MethodInvocationTree invocation -> invocation.getArguments();
                case NewClassTree created -> created.getArguments();
                default -> List.<ExpressionTree>of();
            };
            for (var i = index; i < arguments.size(); i++) {
                found.add(source(new TreePath(call, arguments.get(i))));
                if (!varargs) {
                    break;
                }
            }
        }
        return found;
    }

    /**
     * What a method returns: the values of its {@code return}s (not those of the lambdas and classes in it); for a
     * record's accessor javac made, its field's sources.
     */
    private List<Place> returns(ExecutableElement method) {
        if (implicitAccessor(method)) {
            var field = ElementFilter.fieldsIn(method.getEnclosingElement().getEnclosedElements()).stream()
                .filter(each -> each.getSimpleName().contentEquals(method.getSimpleName()))
                .findFirst()
                .orElse(null);
            return (field == null) ? List.of() : variableSources(field);
        }
        var found = new ArrayList<Place>();
        var declared = declaration(method);
        if ((declared == null) || !(declared.getLeaf() instanceof MethodTree tree) || (tree.getBody() == null)) {
            return found;
        }
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitReturn(ReturnTree returned, Void unused) {
                if (returned.getExpression() != null) {
                    found.add(source(new TreePath(getCurrentPath(), returned.getExpression())));
                }
                return null;
            }

            @Override
            public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                return null;
            }

            @Override
            public Void visitClass(ClassTree type, Void unused) {
                return null;
            }
        }.scan(new TreePath(declared, tree.getBody()), null);
        return found;
    }

    private List<Place> valueSources(TreePath path) {
        return switch (path.getLeaf()) {
            case ParenthesizedTree inner -> valueSources(new TreePath(path, inner.getExpression()));
            case TypeCastTree cast -> valueSources(new TreePath(path, cast.getExpression()));
            case ConditionalExpressionTree choice -> List.of(
                source(new TreePath(path, choice.getTrueExpression())),
                source(new TreePath(path, choice.getFalseExpression()))
            );
            case SwitchExpressionTree _ -> results(path).stream().map(this::source).toList();
            case AssignmentTree assignment -> List.of(source(new TreePath(path, assignment.getExpression())));
            case IdentifierTree _, MemberSelectTree _ -> {
                yield (element(path) instanceof VariableElement variable) ? variableSources(variable) : List.of();
            }
            case MethodInvocationTree call -> (invoked(path, call) instanceof ExecutableElement method) ? returns(method) : List.of();
            default -> List.of();
        };
    }

    /**
     * The values a switch expression's cases give: the expressions of {@code ->} cases, and what {@code yield}s give.
     */
    private static List<TreePath> results(TreePath switchPath) {
        var found = new ArrayList<TreePath>();
        for (var each : ((SwitchExpressionTree) switchPath.getLeaf()).getCases()) {
            var casePath = new TreePath(switchPath, each);
            if ((each.getCaseKind() == CaseTree.CaseKind.RULE) && (each.getBody() instanceof ExpressionTree result)) {
                found.add(new TreePath(casePath, result));
                continue;
            }
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitYield(YieldTree yielded, Void unused) {
                    found.add(new TreePath(getCurrentPath(), yielded.getValue()));
                    return null;
                }

                @Override
                public Void visitSwitchExpression(SwitchExpressionTree inner, Void unused) {
                    return null;
                }

                @Override
                public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                    return null;
                }

                @Override
                public Void visitClass(ClassTree type, Void unused) {
                    return null;
                }
            }.scan(casePath, null);
        }
        return found;
    }

    /**
     * An expression a value comes from, which ends the flow when the value is made there or nothing more is known of it.
     */
    private Place source(TreePath path) {
        return expression(path, endsHere(path));
    }

    private boolean endsHere(TreePath path) {
        return switch (path.getLeaf()) {
            case ParenthesizedTree inner -> endsHere(new TreePath(path, inner.getExpression()));
            case TypeCastTree cast -> endsHere(new TreePath(path, cast.getExpression()));
            case ConditionalExpressionTree _, SwitchExpressionTree _, AssignmentTree _ -> false;
            case IdentifierTree _, MemberSelectTree _ -> !(element(path) instanceof VariableElement variable) || !inSource(variable);
            case MethodInvocationTree call -> !(invoked(path, call) instanceof ExecutableElement method) || !inSource(method);
            default -> true;
        };
    }

    // ---- from here ---------------------------------------------------------------------------------------------

    private List<Place> targets(Subject subject) {
        return switch (subject) {
            case Variable(var variable, _) -> reads(variable);
            case Method(var method, _) -> callers(method);
            case Value(var path) -> valueTargets(path);
        };
    }

    /**
     * Where a variable is read (not where it is only assigned or updated); a record's field also where its accessor is
     * called.
     */
    private List<Place> reads(VariableElement variable) {
        var found = new ArrayList<Place>();
        for (var unit : units) {
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitIdentifier(IdentifierTree tree, Void unused) {
                    read(getCurrentPath());
                    return null;
                }

                @Override
                public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
                    read(getCurrentPath());
                    return super.visitMemberSelect(tree, unused);
                }

                private void read(TreePath path) {
                    if (variable.equals(element(path)) && !written(path) && !updated(path)) {
                        found.add(use(path));
                    }
                }
            }.scan(unit, null);
        }
        if (componentField(variable)) {
            var accessor = ElementFilter.methodsIn(variable.getEnclosingElement().getEnclosedElements()).stream()
                .filter(method -> method.getSimpleName().contentEquals(variable.getSimpleName()) && method.getParameters().isEmpty())
                .findFirst()
                .orElse(null);
            if (accessor != null) {
                found.addAll(callers(accessor));
            }
        }
        return found;
    }

    private List<Place> callers(ExecutableElement method) {
        return calls(method).stream().map(this::use).toList();
    }

    /**
     * Where the value of an expression goes: the variable it is assigned to or initializes, the parameter it is passed
     * to, or, returned, the calls of its method.
     */
    private List<Place> valueTargets(TreePath path) {
        var at = climbed(path);
        var parentPath = at.getParentPath();
        if (parentPath == null) {
            return List.of();
        }
        var leaf = at.getLeaf();
        return switch (parentPath.getLeaf()) {
            case AssignmentTree assignment when assignment.getExpression() == leaf -> {
                yield List.of(assigned(new TreePath(parentPath, assignment.getVariable())));
            }
            case CompoundAssignmentTree assignment when assignment.getExpression() == leaf -> {
                yield List.of(assigned(new TreePath(parentPath, assignment.getVariable())));
            }
            case VariableTree variable when variable.getInitializer() == leaf -> {
                yield List.of(declared(parentPath, variable.getName().toString()));
            }
            case MethodInvocationTree call when call.getArguments().contains(leaf) -> {
                yield parameter(invoked(parentPath, call), call.getArguments().indexOf(leaf));
            }
            case NewClassTree created when created.getArguments().contains(leaf) -> {
                yield parameter(element(parentPath), created.getArguments().indexOf(leaf));
            }
            case ReturnTree _ -> (enclosingMethod(parentPath) instanceof ExecutableElement method) ? callers(method) : List.of();
            default -> List.of();
        };
    }

    private Place assigned(TreePath target) {
        return expression(target, !(element(target) instanceof VariableElement));
    }

    private List<Place> parameter(Element invoked, int index) {
        if (!(invoked instanceof ExecutableElement method) || method.getParameters().isEmpty()) {
            return List.of();
        }
        VariableElement parameter = method.getParameters().get(Math.min(index, method.getParameters().size() - 1));
        if ((method.getKind() == ElementKind.CONSTRUCTOR) &&
            (context.elements.getOrigin(method) == Elements.Origin.MANDATED) &&
            (method.getEnclosingElement().getKind() == ElementKind.RECORD)) {
            // The constructor javac made for a record has no text: its parameters are the components in the header.
            var name = parameter.getSimpleName();
            parameter = ElementFilter.fieldsIn(method.getEnclosingElement().getEnclosedElements()).stream()
                .filter(field -> field.getSimpleName().contentEquals(name))
                .findFirst()
                .orElse(parameter);
        }
        var declared = declaration(parameter);
        return (declared == null) ? List.of() : List.of(declared(declared, parameter.getSimpleName().toString()));
    }

    /**
     * A place a value is used, which ends the flow unless the value goes on from there.
     */
    private Place use(TreePath path) {
        return expression(path, !goesOn(path));
    }

    private boolean goesOn(TreePath path) {
        var at = climbed(path);
        var parentPath = at.getParentPath();
        if (parentPath == null) {
            return false;
        }
        var leaf = at.getLeaf();
        return switch (parentPath.getLeaf()) {
            case AssignmentTree assignment -> assignment.getExpression() == leaf;
            case CompoundAssignmentTree assignment -> assignment.getExpression() == leaf;
            case VariableTree variable -> variable.getInitializer() == leaf;
            case MethodInvocationTree call -> call.getArguments().contains(leaf) && inSource(invoked(parentPath, call));
            case NewClassTree created -> created.getArguments().contains(leaf) && inSource(element(parentPath));
            case ReturnTree _ -> enclosingMethod(parentPath) != null;
            default -> false;
        };
    }

    /**
     * The expression whose value an expression's value is: up through parentheses, casts, a conditional's branches and a
     * switch expression's results.
     */
    private static TreePath climbed(TreePath path) {
        var at = path;
        while (at.getParentPath() != null) {
            var parentPath = at.getParentPath();
            var leaf = at.getLeaf();
            switch (parentPath.getLeaf()) {
                case ParenthesizedTree _, TypeCastTree _ -> at = parentPath;
                case ConditionalExpressionTree choice when choice.getCondition() != leaf -> at = parentPath;
                case CaseTree each when (each.getBody() == leaf) &&
                    (parentPath.getParentPath().getLeaf() instanceof SwitchExpressionTree) -> {
                    at = parentPath.getParentPath();
                }
                case YieldTree _ -> {
                    var switchPath = parentPath;
                    while ((switchPath != null) && !(switchPath.getLeaf() instanceof SwitchExpressionTree)) {
                        switchPath = switchPath.getParentPath();
                    }
                    if (switchPath == null) {
                        return at;
                    }
                    at = switchPath;
                }
                default -> {
                    return at;
                }
            }
        }
        return at;
    }

    // ---- shared ------------------------------------------------------------------------------------------------

    /**
     * The calls of a method, or of a method it overrides, which may run it: invocations, {@code new} for a
     * constructor, and {@code this(…)} and {@code super(…)}.
     */
    private List<TreePath> calls(ExecutableElement method) {
        var found = new ArrayList<TreePath>();
        for (var unit : units) {
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                    if (reaches(invoked(getCurrentPath(), tree), method)) {
                        found.add(getCurrentPath());
                    }
                    return super.visitMethodInvocation(tree, unused);
                }

                @Override
                public Void visitNewClass(NewClassTree tree, Void unused) {
                    if (reaches(element(getCurrentPath()), method)) {
                        found.add(getCurrentPath());
                    }
                    return super.visitNewClass(tree, unused);
                }
            }.scan(unit, null);
        }
        return found;
    }

    private boolean reaches(Element invoked, ExecutableElement method) {
        if (method.equals(invoked)) {
            return true;
        }
        return (invoked instanceof ExecutableElement other) &&
            (method.getKind() == ElementKind.METHOD) &&
            (other.getKind() == ElementKind.METHOD) &&
            other.getSimpleName().contentEquals(method.getSimpleName()) &&
            (method.getEnclosingElement() instanceof TypeElement type) &&
            context.elements.overrides(method, other, type);
    }

    private Element invoked(TreePath callPath, MethodInvocationTree call) {
        return element(new TreePath(callPath, call.getMethodSelect()));
    }

    private static TreePath unwrapped(TreePath path) {
        return switch (path.getLeaf()) {
            case ParenthesizedTree inner -> unwrapped(new TreePath(path, inner.getExpression()));
            case TypeCastTree cast -> unwrapped(new TreePath(path, cast.getExpression()));
            default -> path;
        };
    }

    private static boolean written(TreePath path) {
        return (path.getParentPath() != null) &&
            (path.getParentPath().getLeaf() instanceof AssignmentTree assignment) &&
            (assignment.getVariable() == path.getLeaf());
    }

    private static boolean updated(TreePath path) {
        if (path.getParentPath() == null) {
            return false;
        }
        return switch (path.getParentPath().getLeaf()) {
            case CompoundAssignmentTree assignment -> assignment.getVariable() == path.getLeaf();
            case UnaryTree unary -> switch (unary.getKind()) {
                case PREFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_INCREMENT, POSTFIX_DECREMENT -> true;
                default -> false;
            };
            default -> false;
        };
    }

    /**
     * The method a {@code return} returns from; null in a lambda, whose value goes wherever the lambda is called.
     */
    private Element enclosingMethod(TreePath path) {
        for (var at = path; at != null; at = at.getParentPath()) {
            switch (at.getLeaf()) {
                case LambdaExpressionTree _, ClassTree _ -> {
                    return null;
                }
                case MethodTree _ -> {
                    return element(at);
                }
                default -> {
                }
            }
        }
        return null;
    }

    /**
     * Where an element is declared among this task's files, or null.
     */
    private TreePath declaration(Element element) {
        try {
            var path = context.trees.getPath(element);
            return ((path != null) && units.contains(path.getCompilationUnit())) ? path : null;
        } catch (RuntimeException _) {
            return null;
        }
    }

    private boolean inSource(Element element) {
        return (element != null) && (context.declaration(element) instanceof Declaration.InSource);
    }

    private static boolean componentField(VariableElement variable) {
        return (variable.getKind() == ElementKind.FIELD) &&
            (variable.getEnclosingElement() instanceof TypeElement record) &&
            (record.getKind() == ElementKind.RECORD) &&
            hasComponent(record, variable.getSimpleName()) &&
            !variable.getModifiers().contains(Modifier.STATIC);
    }

    private boolean implicitAccessor(ExecutableElement method) {
        return (method.getKind() == ElementKind.METHOD) &&
            method.getParameters().isEmpty() &&
            (method.getEnclosingElement() instanceof TypeElement record) &&
            (record.getKind() == ElementKind.RECORD) &&
            hasComponent(record, method.getSimpleName()) &&
            ((declaration(method) == null) || (context.elements.getOrigin(method) == Elements.Origin.MANDATED));
    }

    private static boolean hasComponent(TypeElement record, Name name) {
        return record.getRecordComponents().stream().anyMatch(component -> component.getSimpleName().contentEquals(name));
    }

    private static VariableElement field(RecordComponentElement component) {
        return ElementFilter.fieldsIn(component.getEnclosingElement().getEnclosedElements()).stream()
            .filter(field -> field.getSimpleName().contentEquals(component.getSimpleName()))
            .findFirst()
            .orElse(null);
    }

    private Element element(TreePath path) {
        try {
            return context.trees.getElement(path);
        } catch (RuntimeException _) {
            return null;
        }
    }

    // ---- places ------------------------------------------------------------------------------------------------

    private String describe(Subject subject) {
        return switch (subject) {
            case Variable(var variable, _) -> variable.getSimpleName().toString();
            case Method(var method, _) -> method.getSimpleName() + "()";
            case Value(var path) -> {
                var unit = path.getCompilationUnit();
                var text = context.lines(unit).text;
                var start = Math.max(0, startOf(unit, path.getLeaf()));
                var end = Math.min(text.length(), Math.max(start, endOf(unit, path.getLeaf())));
                var shown = text.substring(start, end).replaceAll("\\s+", " ");
                yield (shown.length() > DESCRIPTION_LENGTH) ? shown.substring(0, DESCRIPTION_LENGTH) + "…" : shown;
            }
        };
    }

    private Place place(Subject subject) {
        return switch (subject) {
            case Variable(var variable, var at) -> (at.getLeaf() instanceof VariableTree)
                ? declared(at, variable.getSimpleName().toString())
                : expression(at, false);
            case Method(var method, var at) -> (at.getLeaf() instanceof MethodTree)
                ? declared(at, method.getSimpleName().toString())
                : expression(at, false);
            case Value(var path) -> expression(path, false);
        };
    }

    private Place expression(TreePath path, boolean leaf) {
        var unit = path.getCompilationUnit();
        return place(unit, startOf(unit, path.getLeaf()), endOf(unit, path.getLeaf()), leaf);
    }

    /**
     * The name of a variable or method where it is declared, which the flow goes on from.
     */
    private Place declared(TreePath path, String name) {
        var unit = path.getCompilationUnit();
        var start = context.nameStart(unit, path.getLeaf(), name);
        return place(unit, start, start + name.length(), false);
    }

    private Place place(CompilationUnitTree unit, int start, int end, boolean leaf) {
        var file = context.pathOf(unit.getSourceFile());
        if ((file == null) || (start < 0) || (end < start)) {
            return null;
        }
        var lines = context.lines(unit);
        var from = lines.pos(start);
        return new Place(file, from, lines.pos(end), lines.line(from.line()), leaf);
    }

    private int startOf(CompilationUnitTree unit, Tree tree) {
        return (int) context.positions.getStartPosition(tree);
    }

    private int endOf(CompilationUnitTree unit, Tree tree) {
        return (int) context.positions.getEndPosition(tree);
    }
}
