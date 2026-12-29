package decaf4j.analysis;

import com.sun.source.tree.CompilationUnitTree;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;

/**
 * Keys of declarations, by which documentation links to other documentation, and what the references in a Javadoc comment,
 * such as {@code Map.Entry#getKey()}, refer to. A key is a type's qualified name, and for a member {@code #}, its name
 * and, for a method, its parameters' types in short, in parentheses.
 */
final class DocLinks {

    private final Elements elements;

    DocLinks(Elements elements) {
        this.elements = elements;
    }

    /**
     * The key of a type or a member; null for anything else, as a variable of a method.
     */
    static String key(Element element) {
        if (element instanceof TypeElement type) {
            return type.getQualifiedName().isEmpty() ? null : type.getQualifiedName().toString();
        }
        if (!(element.getEnclosingElement() instanceof TypeElement owner) || owner.getQualifiedName().isEmpty()) {
            return null;
        }
        var name = owner.getQualifiedName() + "#";
        if (element instanceof ExecutableElement method) {
            var simple = (method.getKind() == ElementKind.CONSTRUCTOR) ? owner.getSimpleName() : method.getSimpleName();
            return name + simple + "(" + String.join(",", SourceDocs.types(method)) + ")";
        }
        return name + element.getSimpleName();
    }

    /**
     * What a key names, or null when there is no such thing.
     */
    Element element(String key) {
        var hash = key.indexOf('#');
        var type = elements.getTypeElement((hash < 0) ? key : key.substring(0, hash));
        return ((type == null) || (hash < 0)) ? type : member(type, key.substring(hash + 1));
    }

    /**
     * What a reference in the documentation of {@code context} refers to, whose file is {@code unit}; null when it
     * cannot be told.
     */
    Element resolve(String reference, Element context, CompilationUnitTree unit) {
        var plain = reference.strip();
        var slash = plain.indexOf('/');
        if (slash >= 0) {
            // A module's name comes before it.
            plain = plain.substring(slash + 1);
        }
        var hash = plain.indexOf('#');
        var typeName = withoutArguments((hash < 0) ? plain : plain.substring(0, hash));
        var here = typeOf(context);
        if (typeName.isEmpty()) {
            if (hash < 0) {
                return null;
            }
            // A member of the class itself, or of one it is in.
            for (Element at = here; at instanceof TypeElement type; at = at.getEnclosingElement()) {
                var member = member(type, plain.substring(hash + 1));
                if (member != null) {
                    return member;
                }
            }
            return null;
        }
        var type = type(typeName, here, unit);
        return ((type == null) || (hash < 0)) ? type : member(type, plain.substring(hash + 1));
    }

    private static TypeElement typeOf(Element element) {
        var at = element;
        while ((at != null) && !(at instanceof TypeElement)) {
            at = at.getEnclosingElement();
        }
        return (TypeElement) at;
    }

    /**
     * A type by its name as a comment writes it: nested in the class it is on or one around it, imported, of the same
     * package or {@code java.lang}, or qualified.
     */
    private TypeElement type(String name, TypeElement here, CompilationUnitTree unit) {
        var dot = name.indexOf('.');
        var first = (dot < 0) ? name : name.substring(0, dot);
        for (Element at = here; at instanceof TypeElement type; at = at.getEnclosingElement()) {
            if (type.getSimpleName().contentEquals(first)) {
                return nested(type, name);
            }
            for (var each : ElementFilter.typesIn(elements.getAllMembers(type))) {
                if (each.getSimpleName().contentEquals(first)) {
                    return nested(each, name);
                }
            }
        }
        var candidates = new ArrayList<String>();
        var onDemand = new ArrayList<String>();
        if (unit != null) {
            for (var each : unit.getImports()) {
                var imported = each.getQualifiedIdentifier().toString();
                if (imported.endsWith("." + first)) {
                    candidates.add(imported);
                } else if (imported.endsWith(".*")) {
                    onDemand.add(imported.substring(0, imported.length() - 1) + first);
                }
            }
        }
        if (here != null) {
            var pack = elements.getPackageOf(here);
            candidates.add(pack.isUnnamed() ? first : pack.getQualifiedName() + "." + first);
        }
        candidates.addAll(onDemand);
        candidates.add("java.lang." + first);
        for (var candidate : candidates) {
            var found = elements.getTypeElement(candidate);
            if (found != null) {
                return nested(found, name);
            }
        }
        return elements.getTypeElement(name);
    }

    /**
     * The type a dotted name names, whose first part is {@code from}.
     */
    private static TypeElement nested(TypeElement from, String name) {
        var at = from;
        var parts = List.of(name.split("\\."));
        for (var part : parts.subList(1, parts.size())) {
            var next = ElementFilter.typesIn(at.getEnclosedElements()).stream()
                .filter(each -> each.getSimpleName().contentEquals(part))
                .findFirst()
                .orElse(null);
            if (next == null) {
                return null;
            }
            at = next;
        }
        return at;
    }

    /**
     * A member of a type, its own or inherited: {@code name}, or {@code name(int,String)} to tell overloads apart, whose
     * parameters may be named too. A method whose parameters match none is the first of the name.
     */
    private Element member(TypeElement type, String wanted) {
        var open = wanted.indexOf('(');
        var name = ((open < 0) ? wanted : wanted.substring(0, open)).strip();
        var constructor = type.getSimpleName().contentEquals(name) || name.equals("<init>");
        List<? extends Element> members = constructor ? type.getEnclosedElements() : elements.getAllMembers(type);
        var named = new ArrayList<Element>();
        for (var each : members) {
            var matches = constructor ? (each.getKind() == ElementKind.CONSTRUCTOR) : each.getSimpleName().contentEquals(name);
            if (matches && !(each instanceof PackageElement)) {
                named.add(each);
            }
        }
        if (open < 0) {
            // A field is meant before a method of its name.
            return named.stream()
                .filter(each -> !(each instanceof ExecutableElement))
                .findFirst()
                .orElse(named.isEmpty() ? null : named.getFirst());
        }
        var close = wanted.lastIndexOf(')');
        var parameters = parameterTypes(wanted.substring(open + 1, (close < open) ? wanted.length() : close));
        for (var each : named) {
            if ((each instanceof ExecutableElement method) && SourceDocs.types(method).equals(parameters)) {
                return each;
            }
        }
        return named.stream()
            .filter(ExecutableElement.class::isInstance)
            .findFirst()
            .orElse(null);
    }

    private static String withoutArguments(String type) {
        var angle = type.indexOf('<');
        return ((angle < 0) ? type : type.substring(0, angle)).strip();
    }

    /**
     * The types of a reference's parameters, in short; the names some write after them are left out.
     */
    private static List<String> parameterTypes(String parameters) {
        var types = new ArrayList<String>();
        if (parameters.isBlank()) {
            return types;
        }
        for (var each : parameters.replaceAll("<[^<>]*(?:<[^<>]*>[^<>]*)*>", "").split(",")) {
            types.add(SourceDocs.plain(each.strip().replaceFirst("\\s+\\w+$", "")));
        }
        return types;
    }
}
