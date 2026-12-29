package decaf4j.analysis;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;

/**
 * Makes the quick documentation of a declaration: where it is declared, its signature, as it would be written, with the
 * types in it linked to their own, and its Javadoc comment ({@link DocRenderer}).
 */
final class Documenter {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * How long a method's parameters may be together to go on one line.
     */
    private static final int LINE = 70;

    private final JavaAnalyzer.Context context;
    private final SourceDocs sources;
    private final DocLinks links;

    Documenter(JavaAnalyzer.Context context, SourceDocs sources) {
        this.context = context;
        this.sources = sources;
        links = new DocLinks(context.elements);
    }

    DocLinks links() {
        return links;
    }

    /**
     * The documentation of an element; null for what has none, as a package.
     */
    Documentation document(Element element) {
        if ((element instanceof PackageElement) || (element.getKind() == ElementKind.MODULE)) {
            return null;
        }
        var html = new StringBuilder();
        html.append("<div class=\"where\">").append(where(element)).append("</div>");
        html.append("<div class=\"signature\">").append(signature(element)).append("</div>");
        html.append(comment(element));
        return new Documentation(title(element), DocLinks.key(element), html.toString(), context.declaration(element));
    }

    private static String title(Element element) {
        var name = (element.getKind() == ElementKind.CONSTRUCTOR) ?
            element.getEnclosingElement().getSimpleName().toString() :
            element.getSimpleName().toString();
        return (element instanceof ExecutableElement) ? name + "()" : name;
    }

    private static String where(Element element) {
        var enclosing = element.getEnclosingElement();
        return switch (enclosing) {
            case TypeElement type when !type.getQualifiedName().isEmpty() -> {
                yield DocRenderer.anchor(type.getQualifiedName().toString(), HTML.escape(type.getQualifiedName().toString()));
            }
            case PackageElement pack -> pack.isUnnamed() ? "the unnamed package" : HTML.escape(pack.getQualifiedName().toString());
            case ExecutableElement method -> "in " + HTML.escape(title(method));
            case null, default -> "";
        };
    }

    // The comment.

    private String comment(Element element) {
        switch (element.getKind()) {
            case PARAMETER -> {
                return parameterComment((VariableElement) element);
            }
            case LOCAL_VARIABLE, EXCEPTION_PARAMETER, RESOURCE_VARIABLE, BINDING_VARIABLE, TYPE_PARAMETER -> {
                return "";
            }
            default -> {
                // What can have a comment of its own.
            }
        }
        var renderer = renderer(element);
        if ((renderer != null) && renderer.hasComment()) {
            return renderer.render();
        }
        var component = componentComment(element);
        if (component != null) {
            return "<div>" + component + "</div>";
        }
        if (renderer != null) {
            var above = (element instanceof ExecutableElement method) ? documentedAbove(method) : null;
            if (above != null) {
                // What the method it overrides says, told as that one's.
                var owner = above.element().getEnclosingElement().getSimpleName().toString();
                var from = DocRenderer.anchor(DocLinks.key(above.element()), HTML.escape(owner));
                return "<p class=\"note\">From " + from + ":</p>" + above.render();
            }
        }
        if ((element instanceof ExecutableElement method) && (method.getKind() == ElementKind.CONSTRUCTOR)) {
            var type = method.getEnclosingElement();
            var link = DocRenderer.anchor(DocLinks.key(type), HTML.escape(type.getSimpleName().toString()));
            return "<p class=\"note\">No documentation. Its class: " + link + "</p>";
        }
        var why = (renderer == null) ? "No sources to read its documentation from." : "No documentation.";
        return "<p class=\"note\">" + why + "</p>";
    }

    /**
     * The nearest method above one it overrides, at any remove, that has a comment; null when none has.
     */
    private DocRenderer documentedAbove(ExecutableElement method) {
        var overridden = context.overridden(method);
        for (var each : overridden) {
            var renderer = renderer(each);
            if ((renderer != null) && renderer.hasComment()) {
                return renderer;
            }
        }
        for (var each : overridden) {
            var above = documentedAbove(each);
            if (above != null) {
                return above;
            }
        }
        return null;
    }

    /**
     * What a method's comment says of one of its parameters.
     */
    private String parameterComment(VariableElement parameter) {
        if (!(parameter.getEnclosingElement() instanceof ExecutableElement method)) {
            return "";
        }
        var renderer = renderer(method);
        var index = method.getParameters().indexOf(parameter);
        if ((renderer == null) || (index < 0)) {
            return "";
        }
        var said = renderer.parameter(index);
        return (said == null) ? "" : "<div>" + said + "</div>";
    }

    /**
     * What a record's comment says of the component a field or an accessor is of; null when it is of none.
     */
    private String componentComment(Element element) {
        if (!(element.getEnclosingElement() instanceof TypeElement type) || (type.getKind() != ElementKind.RECORD)) {
            return null;
        }
        for (var field : type.getEnclosedElements()) {
            if ((field instanceof VariableElement variable) && field.getSimpleName().equals(element.getSimpleName())) {
                var renderer = renderer(type);
                return (renderer == null) ? null : renderer.component(variable);
            }
        }
        return null;
    }

    /**
     * What renders an element's comment, or null when its source is not to be had.
     */
    DocRenderer renderer(Element element) {
        var found = sources.find(element);
        if (found == null) {
            return null;
        }
        var overridden = (element instanceof ExecutableElement method) ? context.overridden(method) : List.<ExecutableElement>of();
        var made = new ArrayList<DocRenderer>();
        Function<Integer, DocRenderer> above = index -> {
            while ((made.size() <= index) && (made.size() < overridden.size())) {
                made.add(renderer(overridden.get(made.size())));
            }
            for (var i = index; i < made.size(); i++) {
                if (made.get(i) != null) {
                    return made.get(i);
                }
            }
            return null;
        };
        return new DocRenderer(found, element, links, above);
    }

    // The signature.

    private String signature(Element element) {
        var text = new StringBuilder();
        for (var annotation : element.getAnnotationMirrors()) {
            text.append(annotation(annotation));
        }
        switch (element) {
            case TypeElement type -> typeSignature(type, text);
            case ExecutableElement method -> methodSignature(method, text);
            case VariableElement variable -> variableSignature(variable, text);
            case TypeParameterElement parameter -> text.append(typeParameter(parameter));
            default -> text.append(HTML.escape(element.toString()));
        }
        return text.toString();
    }

    private String annotation(AnnotationMirror annotation) {
        var values = annotation.getElementValues().entrySet().stream()
            .map(entry -> HTML.escape(entry.getKey().getSimpleName() + " = " + entry.getValue()))
            .collect(Collectors.joining(", "));
        var type = (TypeElement) annotation.getAnnotationType().asElement();
        var name = DocRenderer.anchor(type.getQualifiedName().toString(), "@" + type.getSimpleName());
        return "<span class=\"annotation\">" + name + (values.isEmpty() ? "" : "(" + values + ")") + "</span><br>";
    }

    private static String keyword(String text) {
        return "<span class=\"keyword\">" + HTML.escape(text) + "</span>";
    }

    private static String modifiers(Element element, Set<Modifier> implied) {
        return element.getModifiers().stream()
            .filter(modifier -> !implied.contains(modifier))
            .map(modifier -> keyword(modifier.toString()) + " ")
            .collect(Collectors.joining());
    }

    private void typeSignature(TypeElement type, StringBuilder text) {
        var kind = switch (type.getKind()) {
            case INTERFACE -> "interface";
            case ENUM -> "enum";
            case RECORD -> "record";
            case ANNOTATION_TYPE -> "@interface";
            default -> "class";
        };
        var implied = switch (type.getKind()) {
            case INTERFACE, ANNOTATION_TYPE -> Set.of(Modifier.ABSTRACT, Modifier.STATIC);
            case ENUM, RECORD -> Set.of(Modifier.FINAL, Modifier.STATIC);
            default -> Set.<Modifier>of();
        };
        text.append(modifiers(type, implied)).append(keyword(kind)).append(' ');
        text.append("<b>").append(HTML.escape(type.getSimpleName().toString())).append("</b>");
        text.append(typeParameters(type.getTypeParameters()));
        if (type.getKind() == ElementKind.RECORD) {
            text.append('(').append(type.getRecordComponents().stream()
                .map(component -> type(component.asType()) + " " + HTML.escape(component.getSimpleName().toString()))
                .collect(Collectors.joining(", "))).append(')');
        }
        var superclass = type.getSuperclass();
        var plain = (superclass.getKind() == TypeKind.NONE) ||
            (type.getKind() == ElementKind.ENUM) ||
            (type.getKind() == ElementKind.RECORD) ||
            superclass.toString().equals("java.lang.Object");
        if (!plain) {
            text.append("<br>").append(keyword("extends")).append(' ').append(type(superclass));
        }
        if (!type.getInterfaces().isEmpty()) {
            text.append("<br>").append(keyword((type.getKind() == ElementKind.INTERFACE) ? "extends" : "implements")).append(' ');
            text.append(type.getInterfaces().stream().map(this::type).collect(Collectors.joining(", ")));
        }
        if (!type.getPermittedSubclasses().isEmpty()) {
            text.append("<br>").append(keyword("permits")).append(' ');
            text.append(type.getPermittedSubclasses().stream().map(this::type).collect(Collectors.joining(", ")));
        }
    }

    private void methodSignature(ExecutableElement method, StringBuilder text) {
        var inInterface = method.getEnclosingElement().getKind().isInterface();
        text.append(modifiers(method, inInterface ? Set.of(Modifier.PUBLIC, Modifier.ABSTRACT) : Set.of()));
        var typeParameters = typeParameters(method.getTypeParameters());
        if (!typeParameters.isEmpty()) {
            text.append(typeParameters).append(' ');
        }
        if (method.getKind() == ElementKind.CONSTRUCTOR) {
            text.append("<b>").append(HTML.escape(method.getEnclosingElement().getSimpleName().toString())).append("</b>");
        } else {
            text.append(type(method.getReturnType())).append(" <b>").append(HTML.escape(method.getSimpleName().toString())).append("</b>");
        }
        var names = sources.parameterNames(method);
        var parameters = new ArrayList<String>();
        var length = 0;
        for (var i = 0; i < method.getParameters().size(); i++) {
            var parameterType = method.getParameters().get(i).asType();
            var last = method.isVarArgs() && (i == method.getParameters().size() - 1) && (parameterType instanceof ArrayType);
            var shown = last ? type(((ArrayType) parameterType).getComponentType()) + "..." : type(parameterType);
            parameters.add(shown + (names.get(i).isEmpty() ? "" : " " + HTML.escape(names.get(i))));
            length += JavaAnalyzer.simple(parameterType).length() + names.get(i).length() + 3;
        }
        if (length > LINE) {
            text.append("(<br>&nbsp;&nbsp;&nbsp;&nbsp;").append(String.join(",<br>&nbsp;&nbsp;&nbsp;&nbsp;", parameters)).append("<br>)");
        } else {
            text.append('(').append(String.join(", ", parameters)).append(')');
        }
        if (!method.getThrownTypes().isEmpty()) {
            text.append("<br>").append(keyword("throws")).append(' ');
            text.append(method.getThrownTypes().stream().map(this::type).collect(Collectors.joining(", ")));
        }
        if (method.getDefaultValue() != null) {
            text.append(' ').append(keyword("default")).append(' ').append(HTML.escape(method.getDefaultValue().toString()));
        }
    }

    private void variableSignature(VariableElement variable, StringBuilder text) {
        if (variable.getKind() == ElementKind.ENUM_CONSTANT) {
            text.append(type(variable.asType())).append(" <b>").append(HTML.escape(variable.getSimpleName().toString())).append("</b>");
            return;
        }
        text.append(modifiers(variable, Set.of())).append(type(variable.asType()));
        text.append(" <b>").append(HTML.escape(variable.getSimpleName().toString())).append("</b>");
        if (variable.getConstantValue() != null) {
            var value = context.elements.getConstantExpression(variable.getConstantValue());
            text.append(" = <span class=\"value\">").append(HTML.escape(value)).append("</span>");
        }
    }

    private String typeParameters(List<? extends TypeParameterElement> parameters) {
        if (parameters.isEmpty()) {
            return "";
        }
        return "&lt;" + parameters.stream().map(this::typeParameter).collect(Collectors.joining(", ")) + "&gt;";
    }

    private String typeParameter(TypeParameterElement parameter) {
        var bounds = parameter.getBounds().stream().filter(bound -> !bound.toString().equals("java.lang.Object")).toList();
        var name = HTML.escape(parameter.getSimpleName().toString());
        if (bounds.isEmpty()) {
            return name;
        }
        return name + " " + keyword("extends") + " " + bounds.stream().map(this::type).collect(Collectors.joining(" &amp; "));
    }

    /**
     * A type in short, each class in it a link to its documentation.
     */
    private String type(TypeMirror type) {
        return switch (type) {
            case DeclaredType declared when declared.asElement() instanceof TypeElement element -> {
                var qualified = element.getQualifiedName().toString();
                var simple = HTML.escape(element.getSimpleName().toString());
                var arguments = declared.getTypeArguments();
                var name = qualified.isEmpty() ? simple : DocRenderer.anchor(qualified, simple);
                yield name + (arguments.isEmpty() ? "" :
                    "&lt;" + arguments.stream().map(this::type).collect(Collectors.joining(", ")) + "&gt;");
            }
            case ArrayType array -> type(array.getComponentType()) + "[]";
            case WildcardType wildcard -> {
                if (wildcard.getExtendsBound() != null) {
                    yield "? " + keyword("extends") + " " + type(wildcard.getExtendsBound());
                }
                yield (wildcard.getSuperBound() == null) ? "?" : "? " + keyword("super") + " " + type(wildcard.getSuperBound());
            }
            case IntersectionType both -> both.getBounds().stream().map(this::type).collect(Collectors.joining(" &amp; "));
            default -> type.getKind().isPrimitive() || (type.getKind() == TypeKind.VOID) ?
                keyword(JavaAnalyzer.simple(type)) :
                HTML.escape(JavaAnalyzer.simple(type));
        };
    }
}
