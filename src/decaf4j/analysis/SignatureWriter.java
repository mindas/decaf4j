package decaf4j.analysis;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attribute;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.attribute.AnnotationDefaultAttribute;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.attribute.DeprecatedAttribute;
import java.lang.classfile.attribute.ExceptionsAttribute;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.InnerClassesAttribute;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.attribute.MethodParametersAttribute;
import java.lang.classfile.attribute.PermittedSubclassesAttribute;
import java.lang.classfile.attribute.RecordAttribute;
import java.lang.classfile.attribute.RecordComponentInfo;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

/**
 * Writes what a class declares, as javac read it from its source, as a class file without code: its supertypes and type
 * parameters, its fields with their constant values, its methods and constructors with what they throw and their
 * parameters' names, its nested classes, a record's components, a sealed type's permitted subclasses, an annotation
 * interface's defaults, and the annotations on all of these. javac reads such a file for what another file uses of the
 * class far faster than it reads the source, as the JDK's own {@code ct.sym} lets it read the platform's classes.
 *
 * <p>Private members are left out: no other file can use them. A class whose declarations name a type javac could not
 * find is not written at all ({@link #write} returns null), so that javac reads its source as before and says nothing
 * about it in the file being edited, rather than that a class file names a class that does not exist.
 */
final class SignatureWriter {

    private static final ClassDesc OBJECT = ClassDesc.of("java.lang.Object");
    private static final ClassDesc DEPRECATED = ClassDesc.of("java.lang.Deprecated");

    /**
     * A type that javac could not resolve, met while writing a class.
     */
    private static final class Unresolved extends RuntimeException {

        Unresolved() {
            super(null, null, false, false);
        }
    }

    private final Elements elements;
    private final Types types;
    private final int major;

    /**
     * A writer for classes analysed for {@code release}, whose class file version they get.
     */
    SignatureWriter(Elements elements, Types types, int release) {
        this.elements = elements;
        this.types = types;
        major = ClassFile.JAVA_8_VERSION + (release - 8);
    }

    /**
     * The class files of a top-level class and the classes nested in it, by binary name; null when any of them names a
     * type javac could not find.
     */
    Map<String, byte[]> write(TypeElement topLevel) {
        var written = new LinkedHashMap<String, byte[]>();
        try {
            write(topLevel, written);
        } catch (Unresolved _) {
            return null;
        }
        return written;
    }

    private void write(TypeElement type, Map<String, byte[]> written) {
        var nested = ElementFilter.typesIn(type.getEnclosedElements());
        var bytes = ClassFile.of().build(desc(type), builder -> build(type, nested, builder));
        written.put(elements.getBinaryName(type).toString(), bytes);
        for (var inner : nested) {
            write(inner, written);
        }
    }

    private void build(TypeElement type, List<TypeElement> nested, ClassBuilder builder) {
        builder.withVersion(major, 0);
        builder.withFlags(classFlags(type));
        var interfaces = new ArrayList<ClassDesc>();
        for (var each : type.getInterfaces()) {
            interfaces.add(erasedDesc(each));
        }
        var superclass = type.getSuperclass();
        builder.withSuperclass((superclass.getKind() == TypeKind.NONE) ? OBJECT : erasedDesc(superclass));
        builder.withInterfaceSymbols(interfaces);
        if (needsSignature(type)) {
            builder.with(SignatureAttribute.of(ClassSignature.parseFrom(classSignature(type))));
        }
        var innerClasses = innerClasses(type, nested);
        if (!innerClasses.isEmpty()) {
            builder.with(InnerClassesAttribute.of(innerClasses));
        }
        if (!type.getPermittedSubclasses().isEmpty()) {
            builder.with(PermittedSubclassesAttribute.ofSymbols(type.getPermittedSubclasses().stream().map(this::erasedDesc).toList()));
        }
        if (type.getKind() == ElementKind.RECORD) {
            var components = new ArrayList<RecordComponentInfo>();
            for (var component : ElementFilter.recordComponentsIn(type.getEnclosedElements())) {
                var attributes = new ArrayList<Attribute<?>>();
                if (needsSignature(component.asType())) {
                    attributes.add(SignatureAttribute.of(Signature.parseFrom(signature(component.asType()))));
                }
                components.add(RecordComponentInfo.of(component.getSimpleName().toString(), erasedDesc(component.asType()), attributes));
            }
            builder.with(RecordAttribute.of(components));
        }
        var annotated = annotations(type);
        if (annotated.deprecated()) {
            builder.with(DeprecatedAttribute.of());
        }
        if (!annotated.annotations().isEmpty()) {
            builder.with(RuntimeVisibleAnnotationsAttribute.of(annotated.annotations()));
        }
        for (var field : ElementFilter.fieldsIn(type.getEnclosedElements())) {
            if (!field.getModifiers().contains(Modifier.PRIVATE)) {
                field(field, builder);
            }
        }
        for (var method : ElementFilter.methodsIn(type.getEnclosedElements())) {
            if (!method.getModifiers().contains(Modifier.PRIVATE)) {
                method(type, method, builder);
            }
        }
        for (var constructor : ElementFilter.constructorsIn(type.getEnclosedElements())) {
            if (!constructor.getModifiers().contains(Modifier.PRIVATE)) {
                method(type, constructor, builder);
            }
        }
    }

    private void field(VariableElement field, ClassBuilder builder) {
        var flags = modifierFlags(field.getModifiers());
        if (field.getKind() == ElementKind.ENUM_CONSTANT) {
            flags |= ClassFile.ACC_ENUM;
        }
        var finalFlags = flags;
        builder.withField(field.getSimpleName().toString(), erasedDesc(field.asType()), fieldBuilder -> {
            fieldBuilder.withFlags(finalFlags);
            if (needsSignature(field.asType())) {
                fieldBuilder.with(SignatureAttribute.of(Signature.parseFrom(signature(field.asType()))));
            }
            var constant = constant(field.getConstantValue());
            if (constant != null) {
                fieldBuilder.with(constant);
            }
            var annotated = annotations(field);
            if (annotated.deprecated()) {
                fieldBuilder.with(DeprecatedAttribute.of());
            }
            if (!annotated.annotations().isEmpty()) {
                fieldBuilder.with(RuntimeVisibleAnnotationsAttribute.of(annotated.annotations()));
            }
        });
    }

    private static ConstantValueAttribute constant(Object value) {
        return switch (value) {
            case null -> null;
            case Integer number -> ConstantValueAttribute.of(number);
            case Long number -> ConstantValueAttribute.of(number);
            case Float number -> ConstantValueAttribute.of(number);
            case Double number -> ConstantValueAttribute.of(number);
            case String text -> ConstantValueAttribute.of(text);
            case Boolean flag -> ConstantValueAttribute.of(flag ? 1 : 0);
            case Character character -> ConstantValueAttribute.of((int) character);
            case Short number -> ConstantValueAttribute.of((int) number);
            case Byte number -> ConstantValueAttribute.of((int) number);
            default -> null;
        };
    }

    private void method(TypeElement owner, ExecutableElement method, ClassBuilder builder) {
        var constructor = method.getKind() == ElementKind.CONSTRUCTOR;
        var parameters = new ArrayList<ClassDesc>();
        // A constructor of an inner class takes the outer instance first, which javac takes off again when it reads it.
        var inner = (owner.getNestingKind() == NestingKind.MEMBER) && !owner.getModifiers().contains(Modifier.STATIC);
        var outerInstance = constructor && inner;
        if (outerInstance) {
            parameters.add(erasedDesc(owner.getEnclosingElement().asType()));
        }
        for (var parameter : method.getParameters()) {
            parameters.add(erasedDesc(parameter.asType()));
        }
        var returned = constructor ? ClassDesc.ofDescriptor("V") : erasedDesc(method.getReturnType());
        var flags = modifierFlags(method.getModifiers());
        if (method.isVarArgs()) {
            flags |= ClassFile.ACC_VARARGS;
        }
        var name = constructor ? "<init>" : method.getSimpleName().toString();
        var thrown = method.getThrownTypes().stream().map(this::erasedDesc).toList();
        var signature = needsSignature(method) ? methodSignature(method) : null;
        builder.withMethod(name, MethodTypeDesc.of(returned, parameters), flags, methodBuilder -> {
            if (!thrown.isEmpty()) {
                methodBuilder.with(ExceptionsAttribute.ofSymbols(thrown));
            }
            if (signature != null) {
                methodBuilder.with(SignatureAttribute.of(MethodSignature.parseFrom(signature)));
            }
            if (!outerInstance && !method.getParameters().isEmpty()) {
                var names = method.getParameters().stream()
                    .map(parameter -> MethodParameterInfo.ofParameter(Optional.of(parameter.getSimpleName().toString()), 0))
                    .toList();
                methodBuilder.with(MethodParametersAttribute.of(names));
            }
            if (method.getDefaultValue() != null) {
                methodBuilder.with(AnnotationDefaultAttribute.of(value(method.getDefaultValue().getValue(), method.getReturnType())));
            }
            var annotated = annotations(method);
            if (annotated.deprecated()) {
                methodBuilder.with(DeprecatedAttribute.of());
            }
            if (!annotated.annotations().isEmpty()) {
                methodBuilder.with(RuntimeVisibleAnnotationsAttribute.of(annotated.annotations()));
            }
        });
    }

    /**
     * The annotations on an element, and whether it is deprecated.
     */
    private value record Annotated(boolean deprecated, List<Annotation> annotations) {
    }

    /**
     * The annotations on an element that javac could resolve, values and all; one it could not is left out.
     */
    private Annotated annotations(Element element) {
        var annotations = new ArrayList<Annotation>();
        for (var mirror : element.getAnnotationMirrors()) {
            try {
                annotations.add(annotation(mirror));
            } catch (Unresolved _) {
                // An annotation of a library not on the classpath says nothing javac needs here.
            }
        }
        var deprecated = elements.isDeprecated(element);
        if (deprecated && annotations.stream().noneMatch(annotation -> annotation.classSymbol().equals(DEPRECATED))) {
            annotations.add(Annotation.of(DEPRECATED));
        }
        return new Annotated(deprecated, annotations);
    }

    private Annotation annotation(AnnotationMirror mirror) {
        var type = mirror.getAnnotationType();
        var values = new ArrayList<AnnotationElement>();
        for (var entry : mirror.getElementValues().entrySet()) {
            var element = entry.getKey();
            var converted = value(entry.getValue().getValue(), element.getReturnType());
            values.add(AnnotationElement.of(element.getSimpleName().toString(), converted));
        }
        return Annotation.of(erasedDesc(type), values);
    }

    /**
     * An annotation's value, of the type its element declares; anything else (javac's stand-in for a value it could not
     * work out) is unresolved.
     */
    private AnnotationValue value(Object value, TypeMirror expected) {
        if ((expected.getKind() == TypeKind.ARRAY) && (value instanceof List<?> items)) {
            var component = ((ArrayType) expected).getComponentType();
            var converted = new ArrayList<AnnotationValue>();
            for (var item : items) {
                // javac's annotation values, which share their simple name with the class file API's.
                converted.add(value(((javax.lang.model.element.AnnotationValue) item).getValue(), component));
            }
            return AnnotationValue.ofArray(converted);
        }
        if (expected.getKind() == TypeKind.ARRAY) {
            // A single value stands for an array of one.
            return AnnotationValue.ofArray(List.of(value(value, ((ArrayType) expected).getComponentType())));
        }
        return switch (expected.getKind()) {
            case BOOLEAN -> (value instanceof Boolean flag) ? AnnotationValue.ofBoolean(flag) : unresolved();
            case BYTE -> (value instanceof Byte number) ? AnnotationValue.ofByte(number) : unresolved();
            case CHAR -> (value instanceof Character character) ? AnnotationValue.ofChar(character) : unresolved();
            case SHORT -> (value instanceof Short number) ? AnnotationValue.ofShort(number) : unresolved();
            case INT -> (value instanceof Integer number) ? AnnotationValue.ofInt(number) : unresolved();
            case LONG -> (value instanceof Long number) ? AnnotationValue.ofLong(number) : unresolved();
            case FLOAT -> (value instanceof Float number) ? AnnotationValue.ofFloat(number) : unresolved();
            case DOUBLE -> (value instanceof Double number) ? AnnotationValue.ofDouble(number) : unresolved();
            case DECLARED -> declaredValue(value, (DeclaredType) expected);
            default -> unresolved();
        };
    }

    private AnnotationValue declaredValue(Object value, DeclaredType expected) {
        var expectedType = (TypeElement) expected.asElement();
        return switch (value) {
            case String text when expectedType.getQualifiedName().contentEquals("java.lang.String") -> AnnotationValue.ofString(text);
            case TypeMirror type when expectedType.getQualifiedName().contentEquals("java.lang.Class") -> {
                yield AnnotationValue.ofClass(erasedDesc(type));
            }
            case VariableElement constant when expectedType.getKind() == ElementKind.ENUM -> {
                yield AnnotationValue.ofEnum(desc((TypeElement) constant.getEnclosingElement()), constant.getSimpleName().toString());
            }
            case AnnotationMirror nested when expectedType.getKind() == ElementKind.ANNOTATION_TYPE -> {
                yield AnnotationValue.ofAnnotation(annotation(nested));
            }
            case null, default -> unresolved();
        };
    }

    private static <T> T unresolved() {
        throw new Unresolved();
    }

    /**
     * The InnerClasses entries a class file needs: the classes it is nested in, itself, and the classes nested in it.
     */
    private List<InnerClassInfo> innerClasses(TypeElement type, List<TypeElement> nested) {
        var chain = new ArrayList<TypeElement>();
        Element at = type;
        while ((at instanceof TypeElement each) && (each.getNestingKind() == NestingKind.MEMBER)) {
            chain.addFirst(each);
            at = each.getEnclosingElement();
        }
        var infos = new ArrayList<InnerClassInfo>();
        for (var each : chain) {
            infos.add(innerClass(each));
        }
        for (var inner : nested) {
            infos.add(innerClass(inner));
        }
        return infos;
    }

    private InnerClassInfo innerClass(TypeElement inner) {
        var outer = (TypeElement) inner.getEnclosingElement();
        return InnerClassInfo.of(desc(inner), Optional.of(desc(outer)), Optional.of(inner.getSimpleName().toString()), nestedFlags(inner));
    }

    private static int classFlags(TypeElement type) {
        var modifiers = type.getModifiers();
        var flags = kindFlags(type);
        if (modifiers.contains(Modifier.PUBLIC) || modifiers.contains(Modifier.PROTECTED)) {
            flags |= ClassFile.ACC_PUBLIC;
        }
        if (modifiers.contains(Modifier.FINAL)) {
            flags |= ClassFile.ACC_FINAL;
        }
        if ((flags & ClassFile.ACC_INTERFACE) == 0) {
            flags |= ClassFile.ACC_SUPER;
        }
        return flags;
    }

    private static int nestedFlags(TypeElement type) {
        var flags = kindFlags(type) | modifierFlags(type.getModifiers());
        // Nested interfaces, enums, records and annotations are static, said or not.
        if (type.getKind() != ElementKind.CLASS) {
            flags |= ClassFile.ACC_STATIC;
        }
        return flags;
    }

    private static int kindFlags(TypeElement type) {
        var abstractFlag = type.getModifiers().contains(Modifier.ABSTRACT) ? ClassFile.ACC_ABSTRACT : 0;
        return switch (type.getKind()) {
            case INTERFACE -> ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT;
            case ANNOTATION_TYPE -> ClassFile.ACC_ANNOTATION | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT;
            case ENUM -> ClassFile.ACC_ENUM | abstractFlag;
            default -> abstractFlag;
        };
    }

    private static int modifierFlags(Set<Modifier> modifiers) {
        var flags = 0;
        for (var modifier : modifiers) {
            flags |= switch (modifier) {
                case PUBLIC -> ClassFile.ACC_PUBLIC;
                case PROTECTED -> ClassFile.ACC_PROTECTED;
                case PRIVATE -> ClassFile.ACC_PRIVATE;
                case STATIC -> ClassFile.ACC_STATIC;
                case FINAL -> ClassFile.ACC_FINAL;
                case ABSTRACT -> ClassFile.ACC_ABSTRACT;
                case SYNCHRONIZED -> ClassFile.ACC_SYNCHRONIZED;
                case NATIVE -> ClassFile.ACC_NATIVE;
                case TRANSIENT -> ClassFile.ACC_TRANSIENT;
                case VOLATILE -> ClassFile.ACC_VOLATILE;
                case STRICTFP -> ClassFile.ACC_STRICT;
                default -> 0;
            };
        }
        return flags;
    }

    // ---- descriptors and signatures ------------------------------------------------------------------------------

    private ClassDesc desc(TypeElement type) {
        return ClassDesc.of(elements.getBinaryName(type).toString());
    }

    private ClassDesc erasedDesc(TypeMirror type) {
        return ClassDesc.ofDescriptor(descriptor(type));
    }

    private String descriptor(TypeMirror type) {
        return switch (type.getKind()) {
            case BOOLEAN -> "Z";
            case BYTE -> "B";
            case CHAR -> "C";
            case SHORT -> "S";
            case INT -> "I";
            case LONG -> "J";
            case FLOAT -> "F";
            case DOUBLE -> "D";
            case VOID -> "V";
            case ARRAY -> "[" + descriptor(((ArrayType) type).getComponentType());
            case DECLARED -> "L" + internalName((TypeElement) ((DeclaredType) type).asElement()) + ";";
            case TYPEVAR, INTERSECTION -> descriptor(types.erasure(type));
            default -> unresolved();
        };
    }

    private String internalName(TypeElement type) {
        return elements.getBinaryName(type).toString().replace('.', '/');
    }

    private boolean needsSignature(TypeElement type) {
        if (!type.getTypeParameters().isEmpty() || needsSignature(type.getSuperclass())) {
            return true;
        }
        return type.getInterfaces().stream().anyMatch(this::needsSignature);
    }

    private boolean needsSignature(ExecutableElement method) {
        if (!method.getTypeParameters().isEmpty() || needsSignature(method.getReturnType())) {
            return true;
        }
        return method.getParameters().stream().anyMatch(parameter -> needsSignature(parameter.asType())) ||
            method.getThrownTypes().stream().anyMatch(thrown -> thrown.getKind() == TypeKind.TYPEVAR);
    }

    /**
     * Whether a type says more than its erasure: a type variable, a parameterized type, or an array of one.
     */
    private boolean needsSignature(TypeMirror type) {
        return switch (type.getKind()) {
            case TYPEVAR -> true;
            case ARRAY -> needsSignature(((ArrayType) type).getComponentType());
            case DECLARED -> {
                var declared = (DeclaredType) type;
                yield !declared.getTypeArguments().isEmpty() || needsSignature(declared.getEnclosingType());
            }
            case ERROR -> unresolved();
            default -> false;
        };
    }

    private String classSignature(TypeElement type) {
        var text = new StringBuilder(typeParameters(type.getTypeParameters()));
        var superclass = type.getSuperclass();
        text.append((superclass.getKind() == TypeKind.NONE) ? "Ljava/lang/Object;" : signature(superclass));
        for (var each : type.getInterfaces()) {
            text.append(signature(each));
        }
        return text.toString();
    }

    private String methodSignature(ExecutableElement method) {
        var text = new StringBuilder(typeParameters(method.getTypeParameters())).append('(');
        for (var parameter : method.getParameters()) {
            text.append(signature(parameter.asType()));
        }
        text.append(')').append((method.getKind() == ElementKind.CONSTRUCTOR) ? "V" : signature(method.getReturnType()));
        if (method.getThrownTypes().stream().anyMatch(thrown -> thrown.getKind() == TypeKind.TYPEVAR)) {
            for (var thrown : method.getThrownTypes()) {
                text.append('^').append(signature(thrown));
            }
        }
        return text.toString();
    }

    private String typeParameters(List<? extends TypeParameterElement> parameters) {
        if (parameters.isEmpty()) {
            return "";
        }
        var text = new StringBuilder("<");
        for (var parameter : parameters) {
            text.append(parameter.getSimpleName());
            var bounds = parameter.getBounds();
            var first = true;
            for (var bound : bounds) {
                // The class bound comes first and may be empty; each interface bound has a colon of its own.
                if (first && isInterface(bound)) {
                    text.append(':');
                }
                text.append(':').append(signature(bound));
                first = false;
            }
            if (bounds.isEmpty()) {
                text.append(":Ljava/lang/Object;");
            }
        }
        return text.append('>').toString();
    }

    private static boolean isInterface(TypeMirror type) {
        return (type instanceof DeclaredType declared) && declared.asElement().getKind().isInterface();
    }

    private String signature(TypeMirror type) {
        return switch (type.getKind()) {
            case TYPEVAR -> "T" + ((TypeVariable) type).asElement().getSimpleName() + ";";
            case ARRAY -> "[" + signature(((ArrayType) type).getComponentType());
            case WILDCARD -> wildcard((WildcardType) type);
            case DECLARED -> classTypeSignature((DeclaredType) type) + ";";
            case ERROR -> unresolved();
            default -> descriptor(type);
        };
    }

    private String wildcard(WildcardType wildcard) {
        if (wildcard.getExtendsBound() != null) {
            return "+" + signature(wildcard.getExtendsBound());
        }
        if (wildcard.getSuperBound() != null) {
            return "-" + signature(wildcard.getSuperBound());
        }
        return "*";
    }

    /**
     * A class type's signature without its closing semicolon: an inner class of a parameterized type goes after it,
     * as {@code Lp/Outer<TT;>.Inner}.
     */
    private String classTypeSignature(DeclaredType type) {
        var element = (TypeElement) type.asElement();
        var enclosing = type.getEnclosingType();
        String text;
        if ((enclosing instanceof DeclaredType outer) && (outer.getKind() == TypeKind.DECLARED) && needsSignature(outer)) {
            text = classTypeSignature(outer) + "." + element.getSimpleName();
        } else {
            text = "L" + internalName(element);
        }
        if (!type.getTypeArguments().isEmpty()) {
            var arguments = new StringBuilder("<");
            for (var argument : type.getTypeArguments()) {
                arguments.append(signature(argument));
            }
            text += arguments.append('>');
        }
        return text;
    }
}
