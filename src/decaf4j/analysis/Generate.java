package decaf4j.analysis;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;

/**
 * Generate (Alt+Insert), Override Methods (Ctrl+O) and Implement Methods (Ctrl+I), as IntelliJ IDEA's: writes into the
 * class at the caret, anonymous ones included, a constructor, getters and setters, {@code equals()} and
 * {@code hashCode()} or {@code toString()} for the fields chosen, or the inherited methods chosen, after the member the
 * caret is in or before.
 *
 * <ul>
 *   <li>A constructor takes the fields chosen, and what the superclass's constructor needs when that has none without
 *   parameters.</li>
 *   <li>An overriding method calls the one it overrides; an implementing one returns {@code null}, {@code 0} or
 *   {@code false}. Their types are the inherited ones as the class sees them, type arguments filled in.</li>
 *   <li>{@code equals()} compares classes with {@code getClass()}, as IntelliJ IDEA's does by default.</li>
 * </ul>
 */
public final class Generate {

    /**
     * What is written.
     */
    public enum Kind {
        CONSTRUCTOR("Constructor"),
        GETTER("Getter"),
        SETTER("Setter"),
        GETTER_AND_SETTER("Getter and Setter"),
        EQUALS_AND_HASH_CODE("equals() and hashCode()"),
        TO_STRING("toString()"),
        OVERRIDE("Override Methods"),
        IMPLEMENT("Implement Methods");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        /**
         * Whether it is about inherited methods rather than the class's fields.
         */
        public boolean ofMethods() {
            return (this == OVERRIDE) || (this == IMPLEMENT);
        }
    }

    /**
     * A field or an inherited method to choose: its id, how it reads, the class it is inherited from (empty for a field),
     * and whether it is chosen to begin with.
     */
    public value record Choice(String id, String label, String from, boolean suggested) {
    }

    /**
     * What there is to choose from, in the class named.
     */
    public value record Proposal(Kind kind, String className, List<Choice> choices) {

        public Proposal {
            choices = List.copyOf(choices);
        }
    }

    private final JavaAnalyzer analyzer;
    private final Path file;
    private final String text;
    private final Map<Path, String> unsaved;
    private final SourceLookup libraries;
    private final BooleanSupplier cancelled;

    Generate(JavaAnalyzer analyzer,
             Path file,
             String text,
             Map<Path, String> unsaved,
             SourceLookup libraries,
             BooleanSupplier cancelled) {
        this.analyzer = analyzer;
        this.file = file.toAbsolutePath().normalize();
        this.text = text;
        this.unsaved = unsaved;
        this.libraries = libraries;
        this.cancelled = cancelled;
    }

    /**
     * The analysis and the class written into.
     */
    private value record Target(JavaAnalyzer.Batch batch, CompilationUnitTree unit, MemberWriter writer, TreePath path, TypeElement type) {

        JavaAnalyzer.Context context() {
            return batch.context;
        }

        String name() {
            return type.getSimpleName().isEmpty() ? "the anonymous class" : type.getSimpleName().toString();
        }

        List<VariableElement> fields() {
            return ElementFilter.fieldsIn(type.getEnclosedElements()).stream()
                .filter(field -> field.getKind() == ElementKind.FIELD)
                .toList();
        }
    }

    Proposal propose(Kind kind, Pos pos) throws IOException {
        var target = target(pos);
        check(kind, target);
        var choices = new ArrayList<Choice>();
        if (kind.ofMethods()) {
            for (var method : inherited(target, kind)) {
                choices.add(new Choice(target.context().key(method), label(target, method), owner(method), kind == Kind.IMPLEMENT));
            }
            if (choices.isEmpty()) {
                var what = (kind == Kind.IMPLEMENT) ? "implement" : "override";
                throw new IllegalArgumentException(target.name() + " has no methods to " + what);
            }
        } else {
            for (var field : candidates(kind, target)) {
                var label = field.getSimpleName() + ": " + JavaAnalyzer.simple(field.asType());
                choices.add(new Choice(field.getSimpleName().toString(), label, "", suggested(kind, field)));
            }
            if (choices.isEmpty() && (kind != Kind.CONSTRUCTOR) && (kind != Kind.TO_STRING)) {
                throw new IllegalArgumentException(target.name() + " has no fields to generate " + kind.label() + " for");
            }
        }
        return new Proposal(kind, target.name(), choices);
    }

    Generated generate(Kind kind, Pos pos, List<String> chosen) throws IOException {
        var target = target(pos);
        check(kind, target);
        var names = new Snippets.TypeNames(target.unit());
        var members = kind.ofMethods() ? methods(kind, target, chosen, names) : forFields(kind, target, chosen, names);
        if (members.isEmpty()) {
            throw new IllegalArgumentException("nothing chosen to generate");
        }
        var edits = new TextEdits(target.batch().text(target.unit()));
        var near = target.context().lines(target.unit()).offset(pos);
        target.writer().insert(target.path(), near, members, edits);
        names.addImports(edits);
        var change = edits.change(file, null);
        var title = switch (kind) {
            case OVERRIDE, IMPLEMENT -> kind.label();
            default -> "Generate " + kind.label();
        };
        return new Generated(new Refactoring(title, List.of(change), List.of()), file, caretIn(change, members.getFirst()));
    }

    /**
     * Where the first line of the body of a member just written is, in the file as it is with it; the end of its first line
     * with a brace when the body is empty.
     */
    static Pos caretIn(Refactoring.FileChange change, String member) {
        var after = change.after();
        var lines = member.split("\n");
        var body = 0;
        while ((body < lines.length - 1) && !lines[body].endsWith("{")) {
            body++;
        }
        // The member's lines as they stand in the file, whatever they are indented by.
        var written = after.split("\n", -1);
        for (var at = 0; at + lines.length <= written.length; at++) {
            var same = true;
            for (var i = 0; (i < lines.length) && same; i++) {
                same = written[at + i].strip().equals(lines[i].strip());
            }
            if (same) {
                var empty = (body + 1 >= lines.length) || lines[body + 1].strip().equals("}");
                var line = at + (empty ? body : body + 1);
                var indent = written[line].length() - written[line].stripLeading().length();
                var column = empty ? written[line].stripTrailing().length() : indent;
                return new Pos(line, column);
            }
        }
        return new Pos(0, 0);
    }

    private Target target(Pos pos) throws IOException {
        var batch = analyzer.analyseTogether(Map.of(file, text), unsaved, Set.of(), cancelled);
        var unit = batch.unit(file);
        var writer = new MemberWriter(batch, unit);
        var path = writer.classAt(batch.context.lines(unit).offset(pos));
        if ((path == null) || !(batch.context.trees.getElement(path) instanceof TypeElement type)) {
            throw new IllegalArgumentException("put the caret in a class");
        }
        return new Target(batch, unit, writer, path, type);
    }

    /**
     * Refuses what cannot be written into a class of that kind, or is there already.
     */
    private static void check(Kind kind, Target target) {
        var type = target.type();
        if ((type.getKind() == ElementKind.INTERFACE) || (type.getKind() == ElementKind.ANNOTATION_TYPE)) {
            throw new IllegalArgumentException(target.name() + " is an interface: put the caret in a class");
        }
        var isRecord = type.getKind() == ElementKind.RECORD;
        switch (kind) {
            case CONSTRUCTOR -> {
                if (isRecord || type.getSimpleName().isEmpty()) {
                    var what = isRecord ? "a record" : "anonymous";
                    throw new IllegalArgumentException(target.name() + " is " + what + ": it has no constructor to generate");
                }
            }
            case GETTER, SETTER, GETTER_AND_SETTER -> {
                if (isRecord) {
                    throw new IllegalArgumentException(target.name() + " is a record, which has its accessors already");
                }
            }
            case EQUALS_AND_HASH_CODE -> {
                if (type.getKind() == ElementKind.ENUM) {
                    throw new IllegalArgumentException(target.name() + " is an enum, whose equals() is final");
                }
                if (declares(target, "equals", 1) || declares(target, "hashCode", 0)) {
                    throw new IllegalArgumentException(target.name() + " has equals() or hashCode() already");
                }
            }
            case TO_STRING -> {
                if (declares(target, "toString", 0)) {
                    throw new IllegalArgumentException(target.name() + " has toString() already");
                }
            }
            case OVERRIDE, IMPLEMENT -> {
            }
        }
    }

    private static boolean declares(Target target, String name, int parameters) {
        return ElementFilter.methodsIn(target.type().getEnclosedElements()).stream()
            .filter(method -> target.context().elements.getOrigin(method) == Elements.Origin.EXPLICIT)
            .anyMatch(method -> method.getSimpleName().contentEquals(name) && (method.getParameters().size() == parameters));
    }

    /**
     * The fields to choose from.
     */
    private static List<VariableElement> candidates(Kind kind, Target target) {
        var found = new ArrayList<VariableElement>();
        for (var field : target.fields()) {
            var modifiers = field.getModifiers();
            var isStatic = modifiers.contains(Modifier.STATIC);
            var fits = switch (kind) {
                case CONSTRUCTOR -> !isStatic && !(modifiers.contains(Modifier.FINAL) && isInitialized(target, field));
                case GETTER -> !declares(target, getter(field), 0);
                case SETTER -> !modifiers.contains(Modifier.FINAL) && !declares(target, setter(field), 1);
                case GETTER_AND_SETTER -> {
                    var missing = !declares(target, getter(field), 0) || !declares(target, setter(field), 1);
                    yield !modifiers.contains(Modifier.FINAL) && missing;
                }
                default -> !isStatic;
            };
            if (fits) {
                found.add(field);
            }
        }
        return found;
    }

    private static boolean isInitialized(Target target, Element field) {
        return (target.context().trees.getTree(field) instanceof VariableTree tree) && (tree.getInitializer() != null);
    }

    /**
     * What is chosen to begin with: for a constructor the fields it must set, for {@code equals()} and {@code toString()}
     * every field, and nothing of the accessors.
     */
    private static boolean suggested(Kind kind, VariableElement field) {
        var modifiers = field.getModifiers();
        return switch (kind) {
            case CONSTRUCTOR -> modifiers.contains(Modifier.FINAL);
            case EQUALS_AND_HASH_CODE -> !modifiers.contains(Modifier.TRANSIENT);
            case TO_STRING -> true;
            default -> false;
        };
    }

    private List<String> forFields(Kind kind, Target target, List<String> chosen, Snippets.TypeNames names) {
        var fields = target.fields().stream()
            .filter(field -> chosen.contains(field.getSimpleName().toString()))
            .toList();
        var members = new ArrayList<String>();
        switch (kind) {
            case CONSTRUCTOR -> members.add(constructor(target, fields, names));
            case EQUALS_AND_HASH_CODE -> {
                if (!fields.isEmpty()) {
                    members.add(equalsMethod(target, fields, names));
                    members.add(hashCodeMethod(target, fields, names));
                }
            }
            case TO_STRING -> members.add(toStringMethod(target, fields, names));
            default -> {
                for (var field : fields) {
                    if ((kind != Kind.SETTER) && !declares(target, getter(field), 0)) {
                        members.add(getterMethod(target, field, names));
                    }
                    if ((kind != Kind.GETTER) && !declares(target, setter(field), 1)) {
                        members.add(setterMethod(target, field, names));
                    }
                }
            }
        }
        return members;
    }

    private String constructor(Target target, List<VariableElement> fields, Snippets.TypeNames names) {
        var type = target.type();
        var unit = indent(target);
        var parameters = new ArrayList<String>();
        var types = new ArrayList<TypeMirror>();
        var body = new StringBuilder();
        var taken = new HashSet<String>();
        for (var field : fields) {
            taken.add(field.getSimpleName().toString());
        }
        var inherited = superConstructor(target);
        if (inherited != null) {
            var called = new ArrayList<String>();
            var given = target.batch().context.types.asMemberOf((DeclaredType) type.getSuperclass(), inherited);
            var parameterTypes = ((ExecutableType) given).getParameterTypes();
            var parameterNames = parameterNames(target, inherited);
            for (var i = 0; i < parameterTypes.size(); i++) {
                var name = Snippets.unique(parameterNames.get(i), taken);
                taken.add(name);
                called.add(name);
                types.add(parameterTypes.get(i));
                parameters.add(names.of(parameterTypes.get(i)) + " " + name);
            }
            body.append(unit).append("super(").append(String.join(", ", called)).append(");\n");
        }
        for (var field : fields) {
            var name = field.getSimpleName();
            types.add(field.asType());
            parameters.add(names.of(field.asType()) + " " + name);
            body.append(unit).append("this.").append(name).append(" = ").append(name).append(";\n");
        }
        for (var existing : ElementFilter.constructorsIn(type.getEnclosedElements())) {
            var written = target.context().elements.getOrigin(existing) == Elements.Origin.EXPLICIT;
            if (written && sameErasure(target, existing, types)) {
                throw new IllegalArgumentException(target.name() + " has a constructor with these parameters already");
            }
        }
        String modifier;
        if (type.getKind() == ElementKind.ENUM) {
            modifier = "";
        } else {
            modifier = type.getModifiers().contains(Modifier.ABSTRACT) ? "protected " : "public ";
        }
        return modifier + type.getSimpleName() + "(" + String.join(", ", parameters) + ") {\n" + body + "}";
    }

    private static boolean sameErasure(Target target, ExecutableElement method, List<TypeMirror> types) {
        var parameters = method.getParameters();
        if (parameters.size() != types.size()) {
            return false;
        }
        var util = target.context().types;
        for (var i = 0; i < types.size(); i++) {
            if (!util.isSameType(util.erasure(parameters.get(i).asType()), util.erasure(types.get(i)))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The superclass's constructor to call, the one with the fewest parameters, when it has none the class can use without
     * any; else null.
     */
    private static ExecutableElement superConstructor(Target target) {
        var type = target.type();
        if (type.getKind() != ElementKind.CLASS) {
            return null;
        }
        if (!(target.context().types.asElement(type.getSuperclass()) instanceof TypeElement superclass)) {
            return null;
        }
        ExecutableElement found = null;
        for (var constructor : ElementFilter.constructorsIn(superclass.getEnclosedElements())) {
            if (!accessible(target, constructor)) {
                continue;
            }
            if (constructor.getParameters().isEmpty()) {
                return null;
            }
            if ((found == null) || (constructor.getParameters().size() < found.getParameters().size())) {
                found = constructor;
            }
        }
        return found;
    }

    /**
     * A getter's name: {@code isX} for a {@code boolean}, {@code getX} for anything else.
     */
    private static String getter(VariableElement field) {
        var name = field.getSimpleName().toString();
        if (field.asType().getKind() == TypeKind.BOOLEAN) {
            return startsWithIs(name) ? name : "is" + capitalized(name);
        }
        return "get" + capitalized(name);
    }

    private static String setter(VariableElement field) {
        var name = field.getSimpleName().toString();
        var isBoolean = field.asType().getKind() == TypeKind.BOOLEAN;
        return "set" + ((isBoolean && startsWithIs(name)) ? name.substring(2) : capitalized(name));
    }

    private static boolean startsWithIs(String name) {
        return (name.length() > 2) && name.startsWith("is") && Character.isUpperCase(name.charAt(2));
    }

    /**
     * A name's first letter made upper case, unless its second is already, as Java Beans have it.
     */
    private static String capitalized(String name) {
        if ((name.length() > 1) && Character.isUpperCase(name.charAt(1))) {
            return name;
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private String getterMethod(Target target, VariableElement field, Snippets.TypeNames names) {
        var type = names.of(field.asType());
        return "public " + statically(field) + type + " " + getter(field) + "() {\n" +
            indent(target) + "return " + field.getSimpleName() + ";\n}";
    }

    private String setterMethod(Target target, VariableElement field, Snippets.TypeNames names) {
        var name = field.getSimpleName();
        var isStatic = field.getModifiers().contains(Modifier.STATIC);
        var owner = isStatic ? target.type().getSimpleName() : "this";
        return "public " + statically(field) + "void " + setter(field) + "(" + names.of(field.asType()) + " " + name + ") {\n" +
            indent(target) + owner + "." + name + " = " + name + ";\n}";
    }

    private static String statically(VariableElement field) {
        return field.getModifiers().contains(Modifier.STATIC) ? "static " : "";
    }

    private String equalsMethod(Target target, List<VariableElement> fields, Snippets.TypeNames names) {
        var unit = indent(target);
        var fieldNames = fields.stream().map(field -> field.getSimpleName().toString()).toList();
        var parameter = Snippets.unique("o", Set.copyOf(fieldNames));
        var other = Snippets.unique("other", Set.copyOf(fieldNames));
        var type = target.type();
        var named = type.getSimpleName().isEmpty() ? names.of(type.asType()) : type.getSimpleName().toString();
        if (!type.getTypeParameters().isEmpty()) {
            named += "<" + String.join(", ", type.getTypeParameters().stream().map(_ -> "?").toList()) + ">";
        }
        var parts = new ArrayList<String>();
        if (superOverrides(target, "equals")) {
            parts.add("super.equals(" + parameter + ")");
        }
        for (var field : fields) {
            parts.add(comparison(target, field, other, names));
        }
        if (parts.size() > 1) {
            parts.replaceAll(part -> part.contains(" == ") ? "(" + part + ")" : part);
        }
        var declared = (analyzer.setup().release() < 10) ? named : "var";
        return "@Override\npublic boolean equals(Object " + parameter + ") {\n" +
            unit + "if (this == " + parameter + ") {\n" +
            unit + unit + "return true;\n" +
            unit + "}\n" +
            unit + "if ((" + parameter + " == null) || (getClass() != " + parameter + ".getClass())) {\n" +
            unit + unit + "return false;\n" +
            unit + "}\n" +
            unit + declared + " " + other + " = (" + named + ") " + parameter + ";\n" +
            unit + "return " + String.join(" &&\n" + unit + unit, parts) + ";\n}";
    }

    private static String comparison(Target target, VariableElement field, String other, Snippets.TypeNames names) {
        var name = field.getSimpleName().toString();
        var theirs = other + "." + name;
        return switch (field.asType().getKind()) {
            case FLOAT -> "Float.compare(" + name + ", " + theirs + ") == 0";
            case DOUBLE -> "Double.compare(" + name + ", " + theirs + ") == 0";
            case BOOLEAN, BYTE, SHORT, INT, LONG, CHAR -> name + " == " + theirs;
            case ARRAY -> {
                var method = named(target, "java.util.Arrays", names) + arrayMethod(field, "equals", "deepEquals");
                yield method + "(" + name + ", " + theirs + ")";
            }
            default -> named(target, "java.util.Objects", names) + ".equals(" + name + ", " + theirs + ")";
        };
    }

    private static String arrayMethod(VariableElement field, String flat, String deep) {
        var component = ((ArrayType) field.asType()).getComponentType();
        return "." + ((component.getKind() == TypeKind.ARRAY) ? deep : flat);
    }

    private static String named(Target target, String qualifiedName, Snippets.TypeNames names) {
        return names.of(target.context().elements.getTypeElement(qualifiedName).asType());
    }

    private String hashCodeMethod(Target target, List<VariableElement> fields, Snippets.TypeNames names) {
        var parts = new ArrayList<String>();
        if (superOverrides(target, "hashCode")) {
            parts.add("super.hashCode()");
        }
        for (var field : fields) {
            var name = field.getSimpleName().toString();
            if (field.asType().getKind() == TypeKind.ARRAY) {
                parts.add(named(target, "java.util.Arrays", names) + arrayMethod(field, "hashCode", "deepHashCode") + "(" + name + ")");
            } else {
                parts.add(name);
            }
        }
        var alone = (parts.size() == 1) && (fields.getFirst().asType().getKind() == TypeKind.ARRAY);
        var value = alone ? parts.getFirst() : named(target, "java.util.Objects", names) + ".hash(" + String.join(", ", parts) + ")";
        return "@Override\npublic int hashCode() {\n" + indent(target) + "return " + value + ";\n}";
    }

    /**
     * Whether a class between this one and {@code Object} has its own {@code equals()} or {@code hashCode()}.
     */
    private static boolean superOverrides(Target target, String name) {
        var types = target.context().types;
        var at = target.type().getSuperclass();
        while (types.asElement(at) instanceof TypeElement superclass) {
            var implicit = superclass.getQualifiedName().toString();
            if (implicit.equals("java.lang.Object") || implicit.equals("java.lang.Record")) {
                return false;
            }
            for (var method : ElementFilter.methodsIn(superclass.getEnclosedElements())) {
                var parameters = name.equals("equals") ? 1 : 0;
                var abstractly = method.getModifiers().contains(Modifier.ABSTRACT);
                if (method.getSimpleName().contentEquals(name) && (method.getParameters().size() == parameters) && !abstractly) {
                    return true;
                }
            }
            at = superclass.getSuperclass();
        }
        return false;
    }

    private String toStringMethod(Target target, List<VariableElement> fields, Snippets.TypeNames names) {
        var unit = indent(target);
        var name = target.type().getSimpleName();
        var text = new StringBuilder("@Override\npublic String toString() {\n");
        if (fields.isEmpty()) {
            return text.append(unit).append("return \"").append(name).append("{}\";\n}").toString();
        }
        text.append(unit).append("return \"").append(name).append("{\" +\n");
        for (var i = 0; i < fields.size(); i++) {
            var field = fields.get(i);
            var fieldName = field.getSimpleName().toString();
            var isText = field.asType().toString().equals("java.lang.String");
            var value = fieldName;
            if (field.asType().getKind() == TypeKind.ARRAY) {
                value = named(target, "java.util.Arrays", names) + arrayMethod(field, "toString", "deepToString") + "(" + fieldName + ")";
            }
            text.append(unit).append(unit).append('"').append((i == 0) ? "" : ", ").append(fieldName).append('=');
            text.append(isText ? "'\" + " + value + " + '\\''" : "\" + " + value).append(" +\n");
        }
        return text.append(unit).append(unit).append("'}';\n}").toString();
    }

    /**
     * The methods a class inherits that it could override, or must implement: the nearest of each signature, those of its
     * superclasses first, {@code Object}'s last.
     */
    private static List<ExecutableElement> inherited(Target target, Kind kind) {
        var context = target.context();
        var types = context.types;
        var type = target.type();
        var declared = (DeclaredType) type.asType();
        var own = ElementFilter.methodsIn(type.getEnclosedElements());
        var found = new ArrayList<ExecutableElement>();
        for (var supertype : supertypes(context, type)) {
            for (var method : ElementFilter.methodsIn(supertype.getEnclosedElements())) {
                var modifiers = method.getModifiers();
                if (modifiers.contains(Modifier.STATIC) || modifiers.contains(Modifier.PRIVATE) || !accessible(target, method)) {
                    continue;
                }
                var signature = (ExecutableType) types.asMemberOf(declared, method);
                Predicate<ExecutableElement> same = each -> {
                    return isSame(context, each, (ExecutableType) types.asMemberOf(declared, each), method, signature);
                };
                var hidden = own.stream().anyMatch(same) || found.stream().anyMatch(same);
                if (!hidden) {
                    found.add(method);
                }
            }
        }
        var result = new ArrayList<ExecutableElement>();
        for (var ofObject : List.of(false, true)) {
            for (var method : found) {
                var modifiers = method.getModifiers();
                var wanted = (kind == Kind.IMPLEMENT) ? modifiers.contains(Modifier.ABSTRACT) : !modifiers.contains(Modifier.FINAL);
                if (wanted && (owner(method).equals("java.lang.Object") == ofObject)) {
                    result.add(method);
                }
            }
        }
        return result;
    }

    private static boolean isSame(JavaAnalyzer.Context context,
                                  ExecutableElement one,
                                  ExecutableType oneType,
                                  ExecutableElement other,
                                  ExecutableType otherType) {
        if (!one.getSimpleName().equals(other.getSimpleName())) {
            return false;
        }
        return context.types.isSubsignature(oneType, otherType) || context.types.isSubsignature(otherType, oneType);
    }

    /**
     * A class's superclasses, the nearest first, then the interfaces of it and of them.
     */
    private static List<TypeElement> supertypes(JavaAnalyzer.Context context, TypeElement type) {
        var classes = new ArrayList<TypeElement>();
        for (var at = type; context.types.asElement(at.getSuperclass()) instanceof TypeElement superclass; at = superclass) {
            if ((superclass.asType().getKind() == TypeKind.ERROR) || classes.contains(superclass)) {
                break;
            }
            classes.add(superclass);
        }
        var found = new ArrayList<>(classes);
        var waiting = new ArrayList<TypeElement>();
        waiting.add(type);
        waiting.addAll(classes);
        while (!waiting.isEmpty()) {
            for (var each : waiting.removeFirst().getInterfaces()) {
                var known = each.getKind() != TypeKind.ERROR;
                if (known && (context.types.asElement(each) instanceof TypeElement element) && !found.contains(element)) {
                    found.add(element);
                    waiting.add(element);
                }
            }
        }
        return found;
    }

    /**
     * Whether a class can use an inherited member: one without a modifier only in its own package.
     */
    private static boolean accessible(Target target, Element member) {
        var modifiers = member.getModifiers();
        if (modifiers.contains(Modifier.PUBLIC) || modifiers.contains(Modifier.PROTECTED)) {
            return true;
        }
        var elements = target.context().elements;
        return !modifiers.contains(Modifier.PRIVATE) && elements.getPackageOf(member).equals(elements.getPackageOf(target.type()));
    }

    private static String owner(ExecutableElement method) {
        return ((TypeElement) method.getEnclosingElement()).getQualifiedName().toString();
    }

    private static String label(Target target, ExecutableElement method) {
        var type = (ExecutableType) target.context().types.asMemberOf((DeclaredType) target.type().asType(), method);
        var parameters = String.join(", ", type.getParameterTypes().stream().map(JavaAnalyzer::simple).toList());
        return method.getSimpleName() + "(" + parameters + "): " + JavaAnalyzer.simple(type.getReturnType());
    }

    private List<String> methods(Kind kind, Target target, List<String> chosen, Snippets.TypeNames names) {
        var members = new ArrayList<String>();
        for (var method : inherited(target, kind)) {
            if (chosen.contains(target.context().key(method))) {
                members.add(override(target, method, names));
            }
        }
        return members;
    }

    private String override(Target target, ExecutableElement method, Snippets.TypeNames names) {
        var type = (ExecutableType) target.context().types.asMemberOf((DeclaredType) target.type().asType(), method);
        var text = new StringBuilder("@Override\n");
        if (method.getModifiers().contains(Modifier.PUBLIC)) {
            text.append("public ");
        } else if (method.getModifiers().contains(Modifier.PROTECTED)) {
            text.append("protected ");
        }
        text.append(typeParameters(type, names));
        text.append(names.of(type.getReturnType())).append(' ').append(method.getSimpleName()).append('(');
        var parameterNames = parameterNames(target, method);
        for (var i = 0; i < parameterNames.size(); i++) {
            var written = names.of(type.getParameterTypes().get(i));
            if (method.isVarArgs() && (i == parameterNames.size() - 1) && written.endsWith("[]")) {
                written = written.substring(0, written.length() - 2) + "...";
            }
            text.append((i == 0) ? "" : ", ").append(written).append(' ').append(parameterNames.get(i));
        }
        text.append(')');
        if (!type.getThrownTypes().isEmpty()) {
            text.append(" throws ").append(String.join(", ", type.getThrownTypes().stream().map(names::of).toList()));
        }
        text.append(" {\n");
        var isVoid = type.getReturnType().getKind() == TypeKind.VOID;
        if (method.getModifiers().contains(Modifier.ABSTRACT)) {
            if (!isVoid) {
                text.append(indent(target)).append("return ").append(MemberWriter.defaultValue(type.getReturnType())).append(";\n");
            }
        } else {
            var call = overridden(target, method, names) + "." + method.getSimpleName() + "(" + String.join(", ", parameterNames) + ");\n";
            text.append(indent(target)).append(isVoid ? "" : "return ").append(call);
        }
        return text.append('}').toString();
    }

    private static String typeParameters(ExecutableType type, Snippets.TypeNames names) {
        var written = new ArrayList<String>();
        for (TypeVariable variable : type.getTypeVariables()) {
            var bound = variable.getUpperBound();
            var bounds = (bound instanceof IntersectionType several) ? several.getBounds() : List.of(bound);
            var named = bounds.stream()
                .filter(each -> !each.toString().equals("java.lang.Object"))
                .map(names::of)
                .toList();
            var name = variable.asElement().getSimpleName().toString();
            written.add(named.isEmpty() ? name : name + " extends " + String.join(" & ", named));
        }
        return written.isEmpty() ? "" : "<" + String.join(", ", written) + "> ";
    }

    /**
     * What the overridden method is called on: {@code super}, or {@code List.super} for a default method of an interface no
     * superclass has.
     */
    private static String overridden(Target target, ExecutableElement method, Snippets.TypeNames names) {
        var types = target.context().types;
        var owner = types.erasure(method.getEnclosingElement().asType());
        var type = target.type();
        var isInterface = method.getEnclosingElement().getKind() == ElementKind.INTERFACE;
        if (!isInterface || types.isSubtype(types.erasure(type.getSuperclass()), owner)) {
            return "super";
        }
        for (var each : type.getInterfaces()) {
            if (types.isSubtype(types.erasure(each), owner)) {
                return names.of(types.erasure(each)) + ".super";
            }
        }
        return "super";
    }

    /**
     * A method's parameters' names, from its class's source where the class file has none, else after their types.
     */
    private List<String> parameterNames(Target target, ExecutableElement method) {
        var known = analyzer.sourceDocs(target.context(), unsaved, libraries).parameterNames(method);
        var names = new ArrayList<String>();
        for (var i = 0; i < known.size(); i++) {
            var name = known.get(i);
            if (name.isEmpty()) {
                name = Snippets.suggestName(target.path(), method.getParameters().get(i).asType(), Set.of());
            }
            names.add(Snippets.unique(name, Set.copyOf(names)));
        }
        return names;
    }

    private static String indent(Target target) {
        return Snippets.indentUnit(target.batch().text(target.unit()));
    }
}
