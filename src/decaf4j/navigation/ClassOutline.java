package decaf4j.navigation;

import java.io.IOException;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Java source showing what a compiled class declares, for a library that publishes no sources: its package, the types
 * it uses (imported), the class with its generics, and its fields, constructors, methods and nested classes, without
 * method bodies and without private members. Read with the JDK's class-file API; parameter names come from the class
 * file when it kept them (its parameter or local variable tables), else they are {@code arg0}, {@code arg1}….
 */
public final class ClassOutline {

    /**
     * How every outline starts, so a stale one from an older format can be told apart and written again.
     */
    public static final String MARKER = "// decaf4j class outline 1:";

    /**
     * Reads another class of the same library, such as a nested class; null when there is none.
     */
    public interface ClassBytes {
        byte[] read(String internalName) throws IOException;
    }

    private static final String INDENT = "    ";
    private static final String BODY = " { /* compiled code */ }";
    private static final String NESTED = "";

    private final String packagePath;
    private final ClassBytes classes;
    private final Map<String, ClassModel> models = new HashMap<>();
    private final Map<String, String> claimed = new HashMap<>();
    private final Set<String> imports = new TreeSet<>();
    private final StringBuilder body = new StringBuilder();

    private ClassOutline(String packagePath, ClassBytes classes) {
        this.packagePath = packagePath;
        this.classes = classes;
    }

    /**
     * The outline of a class file. {@code origin} says where it came from, for the comment at the top; {@code classes}
     * reads its nested classes.
     */
    public static String render(byte[] bytes, String origin, ClassBytes classes) throws IOException {
        ClassModel model;
        try {
            model = ClassFile.of().parse(bytes);
        } catch (IllegalArgumentException e) {
            throw new IOException("not a readable class file: " + e.getMessage(), e);
        }
        var internal = model.thisClass().asInternalName();
        var slash = internal.lastIndexOf('/');
        var packagePath = (slash < 0) ? "" : internal.substring(0, slash);
        var outline = new ClassOutline(packagePath, classes);
        outline.claimed.put(internal.substring(slash + 1), internal.replace('/', '.'));
        outline.reserveNested(model);
        outline.renderClass(model, model.flags().flags(), internal.substring(slash + 1), false, 0);

        var simpleName = internal.substring(slash + 1);
        var text = new StringBuilder();
        text.append(MARKER).append(' ').append(origin).append(" publishes no sources, so this shows what\n");
        text.append("// ").append(simpleName).append(".class declares, without method bodies or private members.\n");
        if (!packagePath.isEmpty()) {
            text.append("\npackage ").append(packagePath.replace('/', '.')).append(";\n");
        }
        if (!outline.imports.isEmpty()) {
            text.append('\n');
            for (var imported : outline.imports) {
                text.append("import ").append(imported).append(";\n");
            }
        }
        return text.append('\n').append(outline.body).toString();
    }

    /**
     * Claims the simple names of the nested classes, so a type elsewhere with one of those names is written out in
     * full rather than imported.
     */
    private void reserveNested(ClassModel model) {
        for (var inner : memberClasses(model)) {
            var name = inner.innerName().orElseThrow().stringValue();
            claimed.putIfAbsent(name, NESTED);
            var nested = model(inner.innerClass().asInternalName());
            if (nested != null) {
                reserveNested(nested);
            }
        }
    }

    private void renderClass(ClassModel model, Set<AccessFlag> flags, String name, boolean inner, int depth) {
        var indent = INDENT.repeat(depth);
        var isInterface = flags.contains(AccessFlag.INTERFACE);
        var isAnnotation = flags.contains(AccessFlag.ANNOTATION);
        var isEnum = flags.contains(AccessFlag.ENUM);
        var superName = model.superclass().map(entry -> entry.asInternalName()).orElse("");
        var isRecord = superName.equals("java/lang/Record") && model.findAttribute(Attributes.record()).isPresent();
        if (isDeprecated(model)) {
            body.append(indent).append("@Deprecated\n");
        }
        body.append(indent).append(visibility(flags));
        if (inner && flags.contains(AccessFlag.STATIC) && !isInterface && !isEnum && !isRecord) {
            body.append("static ");
        }
        if (flags.contains(AccessFlag.ABSTRACT) && !isInterface) {
            body.append("abstract ");
        }
        if (flags.contains(AccessFlag.FINAL) && !isEnum && !isRecord) {
            body.append("final ");
        }
        String kind;
        if (isAnnotation) {
            kind = "@interface ";
        } else if (isInterface) {
            kind = "interface ";
        } else if (isEnum) {
            kind = "enum ";
        } else if (isRecord) {
            kind = "record ";
        } else {
            kind = "class ";
        }
        body.append(kind).append(name);

        var signature = model.findAttribute(Attributes.signature()).map(attribute -> attribute.asClassSignature());
        var supertypes = new ArrayList<String>();
        // An interface, enum or record extends nothing in its source.
        var extendsClass = !isInterface && !isEnum && !isRecord;
        String superclass = null;
        if (signature.isPresent()) {
            body.append(typeParameters(signature.get().typeParameters()).stripTrailing());
            var superSignature = signature.get().superclassSignature();
            if (extendsClass && (superSignature != null) && !superSignature.className().equals("java/lang/Object")) {
                superclass = classType(superSignature);
            }
            for (var supertype : signature.get().superinterfaceSignatures()) {
                if (!(isAnnotation && supertype.className().equals("java/lang/annotation/Annotation"))) {
                    supertypes.add(classType(supertype));
                }
            }
        } else {
            if (extendsClass && !superName.isEmpty() && !superName.equals("java/lang/Object")) {
                superclass = typeName(superName);
            }
            for (var supertype : model.interfaces()) {
                if (!(isAnnotation && supertype.asInternalName().equals("java/lang/annotation/Annotation"))) {
                    supertypes.add(typeName(supertype.asInternalName()));
                }
            }
        }
        if (isRecord) {
            var components = new ArrayList<String>();
            for (var component : model.findAttribute(Attributes.record()).orElseThrow().components()) {
                var type = component.findAttribute(Attributes.signature())
                    .map(attribute -> type(attribute.asTypeSignature()))
                    .orElseGet(() -> type(component.descriptorSymbol()));
                components.add(type + " " + component.name().stringValue());
            }
            body.append('(').append(String.join(", ", components)).append(')');
        }
        if (superclass != null) {
            body.append(" extends ").append(superclass);
        }
        if (!supertypes.isEmpty()) {
            body.append(isInterface ? " extends " : " implements ").append(String.join(", ", supertypes));
        }
        body.append(" {\n");

        var members = new ArrayList<String>();
        if (isEnum) {
            var constants = model.fields().stream()
                .filter(field -> field.flags().has(AccessFlag.ENUM))
                .map(field -> indent + INDENT + field.fieldName().stringValue())
                .toList();
            members.add(String.join(",\n", constants) + ";\n");
        }
        var fields = new StringBuilder();
        for (var field : model.fields()) {
            if (shown(field.flags().flags()) && !field.flags().has(AccessFlag.ENUM)) {
                fields.append(field(field, isInterface, indent + INDENT));
            }
        }
        if (!fields.isEmpty()) {
            members.add(fields.toString());
        }
        var implicitOuter = inner && extendsClass && !flags.contains(AccessFlag.STATIC);
        for (var method : model.methods()) {
            var methodName = method.methodName().stringValue();
            var hidden = methodName.equals("<clinit>") ||
                !shown(method.flags().flags()) ||
                method.flags().has(AccessFlag.BRIDGE) ||
                (isEnum && methodName.equals("<init>")) ||
                (isEnum && isEnumHelper(method));
            if (!hidden) {
                members.add(method(method, name, isInterface, implicitOuter, indent + INDENT));
            }
        }
        body.append(String.join("\n", members));
        var written = !members.isEmpty();
        for (var info : memberClasses(model)) {
            var innerFlags = info.flags();
            var nested = model(info.innerClass().asInternalName());
            if ((nested != null) && shown(innerFlags)) {
                if (written) {
                    body.append('\n');
                }
                written = true;
                renderClass(nested, innerFlags, info.innerName().orElseThrow().stringValue(), true, depth + 1);
            }
        }
        body.append(indent).append("}\n");
    }

    private String field(FieldModel field, boolean inInterface, String indent) {
        var text = new StringBuilder();
        if (isDeprecated(field)) {
            text.append(indent).append("@Deprecated\n");
        }
        var flags = field.flags().flags();
        text.append(indent);
        if (!inInterface) {
            text.append(visibility(flags));
            if (flags.contains(AccessFlag.STATIC)) {
                text.append("static ");
            }
            if (flags.contains(AccessFlag.FINAL)) {
                text.append("final ");
            }
            if (flags.contains(AccessFlag.TRANSIENT)) {
                text.append("transient ");
            }
            if (flags.contains(AccessFlag.VOLATILE)) {
                text.append("volatile ");
            }
        }
        var type = field.findAttribute(Attributes.signature())
            .map(attribute -> type(attribute.asTypeSignature()))
            .orElseGet(() -> type(field.fieldTypeSymbol()));
        text.append(type).append(' ').append(field.fieldName().stringValue());
        var constant = field.findAttribute(Attributes.constantValue());
        if (constant.isPresent()) {
            text.append(" = ").append(literal(constant.get().constant().constantValue(), field.fieldTypeSymbol()));
        }
        return text.append(";\n").toString();
    }

    private String method(MethodModel method, String className, boolean inInterface, boolean implicitOuter, String indent) {
        var text = new StringBuilder();
        if (isDeprecated(method)) {
            text.append(indent).append("@Deprecated\n");
        }
        var flags = method.flags().flags();
        var isStatic = flags.contains(AccessFlag.STATIC);
        var isAbstract = flags.contains(AccessFlag.ABSTRACT);
        text.append(indent);
        if (!inInterface) {
            text.append(visibility(flags));
            if (isAbstract) {
                text.append("abstract ");
            }
        } else if (flags.contains(AccessFlag.PRIVATE)) {
            text.append("private ");
        }
        if (isStatic) {
            text.append("static ");
        }
        if (inInterface && !isAbstract && !isStatic) {
            text.append("default ");
        }
        if (flags.contains(AccessFlag.FINAL)) {
            text.append("final ");
        }
        if (flags.contains(AccessFlag.SYNCHRONIZED)) {
            text.append("synchronized ");
        }
        if (flags.contains(AccessFlag.NATIVE)) {
            text.append("native ");
        }

        var descriptor = method.methodTypeSymbol();
        var count = descriptor.parameterCount();
        var signature = method.findAttribute(Attributes.signature()).map(attribute -> attribute.asMethodSignature());
        var types = new ArrayList<String>();
        var skip = (implicitOuter && method.methodName().stringValue().equals("<init>")) ? 1 : 0;
        if (signature.isPresent() && (signature.get().arguments().size() <= count)) {
            // A generic signature leaves out parameters the compiler adds, such as an inner class's outer instance.
            skip = count - signature.get().arguments().size();
            text.append(typeParameters(signature.get().typeParameters()));
            for (var argument : signature.get().arguments()) {
                types.add(type(argument));
            }
        } else {
            for (var i = skip; i < count; i++) {
                types.add(type(descriptor.parameterType(i)));
            }
        }
        var constructor = method.methodName().stringValue().equals("<init>");
        if (constructor) {
            text.append(className);
        } else {
            var result = signature.map(value -> type(value.result())).orElseGet(() -> type(descriptor.returnType()));
            text.append(result).append(' ').append(method.methodName().stringValue());
        }
        var names = parameterNames(method, isStatic);
        var parameters = new ArrayList<String>();
        for (var i = 0; i < types.size(); i++) {
            var type = types.get(i);
            if ((i == types.size() - 1) && flags.contains(AccessFlag.VARARGS) && type.endsWith("[]")) {
                type = type.substring(0, type.length() - 2) + "...";
            }
            parameters.add(type + " " + names.get(i + skip));
        }
        text.append('(').append(String.join(", ", parameters)).append(')');
        var thrown = new ArrayList<String>();
        if (signature.isPresent() && !signature.get().throwableSignatures().isEmpty()) {
            for (var throwable : signature.get().throwableSignatures()) {
                thrown.add(type(throwable));
            }
        } else {
            method.findAttribute(Attributes.exceptions())
                .ifPresent(attribute -> attribute.exceptions().forEach(entry -> thrown.add(typeName(entry.asInternalName()))));
        }
        if (!thrown.isEmpty()) {
            text.append(" throws ").append(String.join(", ", thrown));
        }
        var bodiless = isAbstract || flags.contains(AccessFlag.NATIVE);
        return text.append(bodiless ? ";" : BODY).append('\n').toString();
    }

    /**
     * The names of all of a method's parameters, those the compiler added included: from its parameter table, else
     * its local variable table, else {@code arg0}, {@code arg1}….
     */
    private static List<String> parameterNames(MethodModel method, boolean isStatic) {
        var descriptor = method.methodTypeSymbol();
        var count = descriptor.parameterCount();
        var names = new ArrayList<String>();
        var table = method.findAttribute(Attributes.methodParameters());
        var named = table.isPresent() &&
            (table.get().parameters().size() == count) &&
            table.get().parameters().stream().allMatch(parameter -> parameter.name().isPresent());
        if (named) {
            for (var parameter : table.get().parameters()) {
                names.add(parameter.name().map(name -> name.stringValue()).orElse("arg" + names.size()));
            }
            return names;
        }
        var bySlot = new HashMap<Integer, String>();
        method.findAttribute(Attributes.code())
            .flatMap(code -> code.findAttribute(Attributes.localVariableTable()))
            .ifPresent(locals -> {
                for (var local : locals.localVariables()) {
                    if (local.startPc() == 0) {
                        bySlot.put(local.slot(), local.name().stringValue());
                    }
                }
            });
        var slot = isStatic ? 0 : 1;
        for (var i = 0; i < count; i++) {
            names.add(bySlot.getOrDefault(slot, "arg" + i));
            var type = descriptor.parameterType(i).descriptorString();
            slot += (type.equals("J") || type.equals("D")) ? 2 : 1;
        }
        return names;
    }

    /**
     * The compiler's {@code values()} and {@code valueOf(String)} of an enum.
     */
    private static boolean isEnumHelper(MethodModel method) {
        var name = method.methodName().stringValue();
        var descriptor = method.methodTypeSymbol();
        return method.flags().has(AccessFlag.STATIC) &&
            ((name.equals("values") && (descriptor.parameterCount() == 0)) ||
                (name.equals("valueOf") && descriptor.descriptorString().startsWith("(Ljava/lang/String;)")));
    }

    private List<InnerClassInfo> memberClasses(ClassModel model) {
        var self = model.thisClass().asInternalName();
        var members = new ArrayList<InnerClassInfo>();
        model.findAttribute(Attributes.innerClasses()).ifPresent(attribute -> {
            for (var info : attribute.classes()) {
                var outer = info.outerClass().map(entry -> entry.asInternalName()).orElse(null);
                if (self.equals(outer) && info.innerName().isPresent() && !info.has(AccessFlag.SYNTHETIC)) {
                    members.add(info);
                }
            }
        });
        return members;
    }

    private ClassModel model(String internalName) {
        if (models.containsKey(internalName)) {
            return models.get(internalName);
        }
        ClassModel model = null;
        try {
            var bytes = classes.read(internalName);
            if (bytes != null) {
                model = ClassFile.of().parse(bytes);
            }
        } catch (IOException | IllegalArgumentException _) {
            // Left out of the outline.
        }
        models.put(internalName, model);
        return model;
    }

    private static boolean shown(Set<AccessFlag> flags) {
        return !flags.contains(AccessFlag.PRIVATE) && !flags.contains(AccessFlag.SYNTHETIC);
    }

    private static String visibility(Set<AccessFlag> flags) {
        if (flags.contains(AccessFlag.PUBLIC)) {
            return "public ";
        }
        if (flags.contains(AccessFlag.PROTECTED)) {
            return "protected ";
        }
        return flags.contains(AccessFlag.PRIVATE) ? "private " : "";
    }

    private static boolean isDeprecated(AttributedElement element) {
        if (element.findAttribute(Attributes.deprecated()).isPresent()) {
            return true;
        }
        return element.findAttribute(Attributes.runtimeVisibleAnnotations())
            .map(attribute -> attribute.annotations().stream()
                .anyMatch(annotation -> annotation.className().stringValue().equals("Ljava/lang/Deprecated;")))
            .orElse(false);
    }

    private String typeParameters(List<Signature.TypeParam> parameters) {
        if (parameters.isEmpty()) {
            return "";
        }
        var texts = new ArrayList<String>();
        for (var parameter : parameters) {
            var bounds = new ArrayList<String>();
            parameter.classBound().ifPresent(bound -> bounds.add(type(bound)));
            for (var bound : parameter.interfaceBounds()) {
                bounds.add(type(bound));
            }
            bounds.remove("Object");
            var text = parameter.identifier();
            if (!bounds.isEmpty()) {
                text += " extends " + String.join(" & ", bounds);
            }
            texts.add(text);
        }
        return "<" + String.join(", ", texts) + "> ";
    }

    private String type(Signature signature) {
        return switch (signature) {
            case Signature.BaseTypeSig base -> primitive(base.baseType());
            case Signature.ArrayTypeSig array -> type(array.componentSignature()) + "[]";
            case Signature.TypeVarSig variable -> variable.identifier();
            case Signature.ClassTypeSig type -> classType(type);
        };
    }

    private String classType(Signature.ClassTypeSig signature) {
        String name;
        if (signature.outerType().isPresent()) {
            name = classType(signature.outerType().get()) + "." + signature.className();
        } else {
            name = typeName(signature.className());
        }
        if (signature.typeArgs().isEmpty()) {
            return name;
        }
        var arguments = new ArrayList<String>();
        for (var argument : signature.typeArgs()) {
            arguments.add(switch (argument) {
                case Signature.TypeArg.Unbounded _ -> "?";
                case Signature.TypeArg.Bounded bounded -> switch (bounded.wildcardIndicator()) {
                    case NONE -> type(bounded.boundType());
                    case EXTENDS -> "? extends " + type(bounded.boundType());
                    case SUPER -> "? super " + type(bounded.boundType());
                };
            });
        }
        return name + "<" + String.join(", ", arguments) + ">";
    }

    private String type(ClassDesc descriptor) {
        if (descriptor.isArray()) {
            return type(descriptor.componentType()) + "[]";
        }
        if (descriptor.isPrimitive()) {
            return descriptor.displayName();
        }
        var text = descriptor.descriptorString();
        return typeName(text.substring(1, text.length() - 1));
    }

    /**
     * How a class is written in the outline: by its simple name, imported, unless that name already stands for another
     * type; nested classes as {@code Outer.Inner}.
     */
    private String typeName(String internalName) {
        var slash = internalName.lastIndexOf('/');
        var packagePart = (slash < 0) ? "" : internalName.substring(0, slash);
        var binary = internalName.substring(slash + 1);
        var dollar = binary.indexOf('$', 1);
        var top = (dollar < 0) ? binary : binary.substring(0, dollar);
        var nested = (dollar < 0) ? "" : "." + binary.substring(dollar + 1).replace('$', '.');
        var qualifiedTop = packagePart.isEmpty() ? top : packagePart.replace('/', '.') + "." + top;
        var owner = claimed.putIfAbsent(top, qualifiedTop);
        if ((owner != null) && !owner.equals(qualifiedTop)) {
            return qualifiedTop + nested;
        }
        if (!packagePart.isEmpty() && !packagePart.equals(packagePath) && !packagePart.equals("java/lang")) {
            imports.add(qualifiedTop);
        }
        return top + nested;
    }

    private static String primitive(char code) {
        return switch (code) {
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'D' -> "double";
            case 'F' -> "float";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'S' -> "short";
            case 'Z' -> "boolean";
            default -> "void";
        };
    }

    /**
     * A field's constant value as Java writes it; booleans and chars are stored as ints, so the field's type decides.
     */
    static String literal(ConstantDesc value, ClassDesc type) {
        var descriptor = type.descriptorString();
        return switch (value) {
            case Integer number when descriptor.equals("Z") -> (number != 0) ? "true" : "false";
            case Integer number when descriptor.equals("C") -> "'" + escape(String.valueOf((char) number.intValue()), '\'') + "'";
            case Integer number -> number.toString();
            case Long number -> number + "L";
            case Float number when number.isNaN() -> "Float.NaN";
            case Float number when number.isInfinite() -> (number > 0) ? "Float.POSITIVE_INFINITY" : "Float.NEGATIVE_INFINITY";
            case Float number -> number + "F";
            case Double number when number.isNaN() -> "Double.NaN";
            case Double number when number.isInfinite() -> (number > 0) ? "Double.POSITIVE_INFINITY" : "Double.NEGATIVE_INFINITY";
            case Double number -> number.toString();
            case String text -> "\"" + escape(text, '"') + "\"";
            default -> value.toString();
        };
    }

    private static String escape(String text, char quote) {
        var out = new StringBuilder();
        for (var i = 0; i < text.length(); i++) {
            var c = text.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c == quote) {
                        out.append('\\').append(c);
                    } else if ((c < 0x20) || ((c >= 0x7f) && (c < 0xa0))) {
                        out.append("\\u%04x".formatted((int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
