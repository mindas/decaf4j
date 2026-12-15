package decaf4j.debug;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.CharValue;
import com.sun.jdi.ClassObjectReference;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;
import java.util.ArrayList;
import java.util.List;

/**
 * How the debugger shows the program's values: a line of text for each, and the rows it opens onto (an object's
 * fields, an array's or a collection's elements, a class's static fields).
 *
 * <p>An object shows as {@code {ArrayList@41}}, its class and an id the debugger gives it, plus what can be told safely:
 * the value inside a box, an enum's name, a collection's size, and the text of {@code toString()} for records and for
 * JDK classes whose {@code toString()} only describes the value (numbers, dates and times, paths). Other classes'
 * {@code toString()} is not called by itself, as it may have side effects or wait for a lock a suspended thread holds;
 * evaluate {@code x.toString()} to see it.
 */
final class Values {

    /**
     * How many of an array's or a collection's elements are listed.
     */
    static final int MAX_ELEMENTS = 100;

    private static final int MAX_TEXT = 300;
    private static final int PREVIEW_ELEMENTS = 10;
    private static final List<String> DESCRIBED_BY_TO_STRING = List.of(
        "java.math.",
        "java.time.",
        "java.util.UUID",
        "java.util.Optional",
        "java.util.Locale",
        "java.util.concurrent.atomic.",
        "java.lang.StringBuilder",
        "java.lang.StringBuffer",
        "java.io.File",
        "java.net.URI",
        "java.net.URL",
        "sun.nio.fs.UnixPath",
        "sun.nio.fs.WindowsPath"
    );

    private Values() {
    }

    /**
     * A row for a value, under {@code name}, with the type it was declared with.
     */
    static Variable variable(String name, String declaredType, Value value, Invocations calls) {
        return variable(name, declaredType, value, null, calls);
    }

    /**
     * A row for a value kept in a slot, which can be changed there; {@code slot} is null for a value kept nowhere.
     */
    static Variable variable(String name, String declaredType, Value value, Slot slot, Invocations calls) {
        var text = text(value, calls);
        return new Variable(name, declaredType, text, value, null, slot, literal(value), isExpandable(value), false);
    }

    /**
     * The row that opens onto a class's static fields; null when it has none.
     */
    static Variable statics(ReferenceType type) {
        var hasStatics = type.visibleFields().stream().anyMatch(Field::isStatic);
        if (!hasStatics) {
            return null;
        }
        var text = "static members of " + simpleName(type.name());
        return new Variable("static", type.name(), text, null, type, null, "", true, false);
    }

    static String text(Value value, Invocations calls) {
        return switch (value) {
            case null -> "null";
            case PrimitiveValue primitive -> primitiveText(primitive, true);
            case StringReference string -> quote(string.value());
            case ArrayReference array -> arrayText(array, calls);
            case ClassObjectReference type -> "class " + type.reflectedType().name();
            case ObjectReference object -> objectText(object, calls);
            default -> value.toString();
        };
    }

    /**
     * A value as Java writes it, whole, for editing: a string or a character quoted and escaped, a number, a boolean,
     * {@code null}; an empty text for any other object.
     */
    static String literal(Value value) {
        return switch (value) {
            case null -> "null";
            case PrimitiveValue primitive -> primitiveText(primitive, true);
            case StringReference string -> "\"" + escape(string.value()) + "\"";
            default -> "";
        };
    }

    static String primitiveText(PrimitiveValue value, boolean quoted) {
        if (value instanceof CharValue character) {
            return quoted ? "'" + escape(Character.toString(character.value())) + "'" : Character.toString(character.value());
        }
        return value.toString();
    }

    /**
     * The rows a value opens onto.
     */
    static List<Variable> children(Variable parent, Invocations calls) {
        if (parent.statics() != null) {
            return fields(parent.statics(), null, true, calls);
        }
        return switch (parent.value()) {
            case ArrayReference array -> {
                var values = array.getValues(0, Math.min(array.length(), MAX_ELEMENTS));
                yield elements(array.length(), values, array, calls);
            }
            case ObjectReference object -> {
                var elements = calls.canCall() ? collectionElements(object, calls) : null;
                yield (elements == null) ? fields(object.referenceType(), object, false, calls) : elements;
            }
            case null, default -> List.of();
        };
    }

    private static boolean isExpandable(Value value) {
        return switch (value) {
            case ArrayReference array -> array.length() > 0;
            case StringReference _, ClassObjectReference _ -> false;
            case ObjectReference object -> Invocations.unbox(object) == null;
            case null, default -> false;
        };
    }

    private static String arrayText(ArrayReference array, Invocations calls) {
        var typeName = array.referenceType().name();
        var length = array.length();
        var bracket = typeName.indexOf('[');
        var shown = simpleName(typeName.substring(0, bracket)) + "[" + length + "]" + typeName.substring(bracket + 2);
        if (length == 0) {
            return shown + " {}";
        }
        var preview = new ArrayList<String>();
        for (var element : array.getValues(0, Math.min(length, PREVIEW_ELEMENTS))) {
            if ((element instanceof ObjectReference) && !(element instanceof StringReference)) {
                return shown;
            }
            preview.add(text(element, calls));
        }
        return shown + " {" + String.join(", ", preview) + ((length > PREVIEW_ELEMENTS) ? ", …}" : "}");
    }

    private static String objectText(ObjectReference object, Invocations calls) {
        var type = object.referenceType();
        var shown = "{" + simpleName(type.name()) + "@" + object.uniqueID() + "}";
        var boxed = Invocations.unbox(object);
        if (boxed != null) {
            return shown + " " + primitiveText(boxed, true);
        }
        if ((type instanceof ClassType classType) && classType.isEnum()) {
            var name = type.fieldByName("name");
            if ((name != null) && (object.getValue(name) instanceof StringReference text)) {
                return shown + " " + text.value();
            }
        }
        if (!calls.canCall()) {
            return shown;
        }
        try {
            if (Invocations.isA(type, "java.util.Collection") || Invocations.isA(type, "java.util.Map")) {
                var size = calls.invokeNoArguments(object, "size", "()I");
                return (size instanceof IntegerValue count) ? shown + " size = " + count.value() : shown;
            }
            if (isDescribedByToString(type)) {
                var text = calls.invokeNoArguments(object, "toString", "()Ljava/lang/String;");
                return (text instanceof StringReference string) ? shown + " " + quote(string.value()) : shown;
            }
        } catch (EvaluationException e) {
            return shown + " (" + e.getMessage() + ")";
        }
        return shown;
    }

    private static boolean isDescribedByToString(ReferenceType type) {
        if ((type instanceof ClassType classType) && (classType.superclass() != null)) {
            if (classType.superclass().name().equals("java.lang.Record")) {
                return true;
            }
        }
        var name = type.name();
        return DESCRIBED_BY_TO_STRING.stream().anyMatch(prefix -> prefix.endsWith(".") ? name.startsWith(prefix) : name.equals(prefix));
    }

    /**
     * A collection's elements, or a map's entries, from {@code toArray()}; null when the object is neither, or the
     * call failed, so its fields show instead.
     */
    private static List<Variable> collectionElements(ObjectReference object, Invocations calls) {
        var type = object.referenceType();
        try {
            ObjectReference collection;
            if (Invocations.isA(type, "java.util.Collection")) {
                collection = object;
            } else if (Invocations.isA(type, "java.util.Map")) {
                collection = (ObjectReference) calls.invokeNoArguments(object, "entrySet", "()Ljava/util/Set;");
            } else {
                return null;
            }
            if (!(calls.invokeNoArguments(collection, "toArray", "()[Ljava/lang/Object;") instanceof ArrayReference array)) {
                return null;
            }
            // The array is a copy: changing its elements would not change the collection.
            return elements(array.length(), array.getValues(0, Math.min(array.length(), MAX_ELEMENTS)), null, calls);
        } catch (EvaluationException | ClassCastException e) {
            return null;
        }
    }

    /**
     * Rows for elements, which can be set in {@code array} when it is not null.
     */
    private static List<Variable> elements(int length, List<Value> values, ArrayReference array, Invocations calls) {
        var rows = new ArrayList<Variable>();
        for (var i = 0; i < values.size(); i++) {
            var value = values.get(i);
            var slot = (array == null) ? null : new Slot.Element(array, i);
            rows.add(variable("[" + i + "]", (value == null) ? "" : value.type().name(), value, slot, calls));
        }
        if (length > values.size()) {
            rows.add(Variable.message("…", (length - values.size()) + " more not shown", false));
        }
        return rows;
    }

    /**
     * An object's instance fields, or a class's static ones, in the order they were declared, with those of
     * superclasses after.
     */
    private static List<Variable> fields(ReferenceType type, ObjectReference object, boolean statics, Invocations calls) {
        var fields = type.visibleFields().stream().filter(field -> field.isStatic() == statics).toList();
        var values = statics ? type.getValues(fields) : object.getValues(fields);
        var rows = new ArrayList<Variable>();
        for (var field : fields) {
            var slot = statics ? new Slot.StaticField(type, field) : new Slot.InstanceField(object, field);
            rows.add(variable(field.name(), field.typeName(), values.get(field), slot, calls));
        }
        if (rows.isEmpty()) {
            rows.add(Variable.message("", statics ? "no static fields" : "no fields", false));
        }
        return rows;
    }

    /**
     * A class's name without its package, with nested classes joined by dots: {@code Map.Entry}.
     */
    static String simpleName(String typeName) {
        return typeName.substring(typeName.lastIndexOf('.') + 1).replace('$', '.');
    }

    static String quote(String text) {
        var shown = (text.length() > MAX_TEXT) ? text.substring(0, MAX_TEXT) + "…" : text;
        return "\"" + escape(shown) + "\"";
    }

    private static String escape(String text) {
        var escaped = new StringBuilder();
        for (var i = 0; i < text.length(); i++) {
            var c = text.charAt(i);
            switch (c) {
                case '\n' -> escaped.append("\\n");
                case '\t' -> escaped.append("\\t");
                case '\r' -> escaped.append("\\r");
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
