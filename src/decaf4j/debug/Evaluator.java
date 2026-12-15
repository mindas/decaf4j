package decaf4j.debug;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.ByteValue;
import com.sun.jdi.CharValue;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.ClassObjectReference;
import com.sun.jdi.ClassType;
import com.sun.jdi.DoubleValue;
import com.sun.jdi.FloatValue;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectCollectedException;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ShortValue;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import decaf4j.debug.Expression.ArrayElement;
import decaf4j.debug.Expression.Binary;
import decaf4j.debug.Expression.Call;
import decaf4j.debug.Expression.Conditional;
import decaf4j.debug.Expression.FieldAccess;
import decaf4j.debug.Expression.Literal;
import decaf4j.debug.Expression.Name;
import decaf4j.debug.Expression.This;
import decaf4j.debug.Expression.Unary;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Works out an {@link Expression} in a frame of a suspended thread, the way Java would there: names are the frame's
 * local variables, then fields of {@code this} and static fields of its class, then classes the program has loaded
 * (by simple name in the frame's package or {@code java.lang}, or fully qualified). Method calls run in the program,
 * in the suspended thread; arithmetic and comparisons are done here with Java's rules for promoting numbers.
 *
 * <p>An expression that names a place (a variable, a field, an array element) is also worked out to that place, its
 * {@link Slot}, and a value can be put into a slot as Java assigns: widened, boxed or unboxed, and narrowed when nothing
 * is lost, as Java does for constants.
 *
 * <p>Calling a method lets the thread run, which makes the frame's mirror stale, so the frame is fetched again for
 * every name.
 */
final class Evaluator {

    /**
     * What a part of an expression stands for: a value, or a class or package named on the way to one, as
     * {@code java.util.List} in {@code java.util.List.of(1)}.
     */
    private sealed interface Operand {
    }

    private value record OfValue(Value value) implements Operand {
    }

    private value record OfType(ReferenceType type) implements Operand {
    }

    private value record OfPackage(String name) implements Operand {
    }

    /**
     * A value, and the slot it was read from when the expression named one; null when it did not.
     */
    value record Located(Value value, Slot slot) {
    }

    private static final Map<String, Integer> NUMERIC_RANK = Map.of(
        "byte", 1,
        "short", 2,
        "char", 2,
        "int", 3,
        "long", 4,
        "float", 5,
        "double", 6
    );

    private final VirtualMachine vm;
    private final ThreadReference thread;
    private final int frameIndex;
    private final Invocations calls;

    /**
     * Names the frame does not have but an expression may use, such as {@code exception} where an exception breakpoint
     * stopped; the frame's own variables and fields come first.
     */
    private final Map<String, Value> extraNames;

    Evaluator(ThreadReference thread, int frameIndex, Invocations calls) {
        this(thread, frameIndex, calls, Map.of());
    }

    Evaluator(ThreadReference thread, int frameIndex, Invocations calls, Map<String, Value> extraNames) {
        this.vm = thread.virtualMachine();
        this.thread = thread;
        this.frameIndex = frameIndex;
        this.calls = calls;
        this.extraNames = Map.copyOf(extraNames);
    }

    /**
     * The value of an expression, with the slot it is kept in when the expression names one, as {@code total},
     * {@code order.count} or {@code items[2]} do. Throws {@link EvaluationException} or {@link IllegalArgumentException}
     * with a message for the user when it cannot be worked out.
     */
    Located locate(String text) {
        var expression = Expression.parse(text);
        return switch (expression) {
            case Name(var name) -> {
                var slot = variable(name);
                yield (slot == null) ? new Located(value(expression), null) : new Located(read(slot), slot);
            }
            case FieldAccess(var target, var name) -> {
                var operand = evaluate(target);
                var slot = fieldSlot(operand, name);
                yield (slot == null) ? new Located(valueOf(field(operand, name)), null) : new Located(read(slot), slot);
            }
            case ArrayElement(var array, var index) -> {
                var slot = elementSlot(value(array), value(index));
                yield new Located(read(slot), slot);
            }
            default -> new Located(value(expression), null);
        };
    }

    /**
     * Puts the value of an expression into a slot, converted as Java would assign it, and returns the value now kept
     * there. Throws {@link EvaluationException} or {@link IllegalArgumentException} with a message for the user when the
     * expression cannot be worked out or its value does not fit.
     */
    Value assign(Slot slot, String text) {
        if (!slot.canSet()) {
            throw new EvaluationException("A final field cannot be changed");
        }
        var value = value(Expression.parse(text));
        var converted = assignable(value, slot.typeName());
        var kept = (converted instanceof ObjectReference object) ? object : null;
        try {
            if (kept != null) {
                // A string made for the assignment belongs to nobody yet: keep it from being collected meanwhile.
                kept.disableCollection();
            }
            switch (slot) {
                case Slot.Local(var index, var local) -> frame(index).setValue(local, converted);
                case Slot.InstanceField(var object, var field) -> object.setValue(field, converted);
                case Slot.StaticField(var type, var field) -> ((ClassType) type).setValue(field, converted);
                case Slot.Element(var array, var index) -> array.setValue(index, converted);
            }
        } catch (InvalidTypeException e) {
            throw new EvaluationException("Cannot put " + what(value) + " into " + a(Values.simpleName(slot.typeName())), e);
        } catch (ClassNotLoadedException e) {
            throw new EvaluationException(slot.typeName() + " is not loaded yet, so only null can be put there", e);
        } catch (ObjectCollectedException e) {
            throw new EvaluationException("The value was collected before it could be put there: try again", e);
        } finally {
            if (kept != null) {
                try {
                    kept.enableCollection();
                } catch (ObjectCollectedException _) {
                    // Nothing to let go of.
                }
            }
        }
        return read(slot);
    }

    private Operand evaluate(Expression expression) {
        return switch (expression) {
            case Literal(var literal) -> new OfValue(mirror(literal));
            case This() -> new OfValue(thisObject());
            case Name(var name) -> name(name);
            case FieldAccess(var target, var name) -> field(evaluate(target), name);
            case ArrayElement(var array, var index) -> new OfValue(element(value(array), value(index)));
            case Call(var target, var name, var arguments) -> new OfValue(call(target, name, arguments));
            case Unary(var operator, var operand) -> new OfValue(unary(operator, value(operand)));
            case Binary(var operator, var left, var right) -> new OfValue(binary(operator, left, right));
            case Conditional(var condition, var then, var otherwise) -> {
                yield new OfValue(isTrue(value(condition), "?:") ? value(then) : value(otherwise));
            }
        };
    }

    private Value value(Expression expression) {
        return valueOf(evaluate(expression));
    }

    private static Value valueOf(Operand operand) {
        return switch (operand) {
            case OfValue(var value) -> value;
            case OfType(var type) -> throw new EvaluationException(type.name() + " is a class, not a value");
            case OfPackage(var name) -> throw new EvaluationException("Cannot find a variable or class named " + name);
        };
    }

    private StackFrame frame() {
        return frame(frameIndex);
    }

    private StackFrame frame(int index) {
        try {
            return thread.frame(index);
        } catch (IncompatibleThreadStateException | IndexOutOfBoundsException e) {
            throw new EvaluationException("The thread is no longer suspended there", e);
        }
    }

    private Value read(Slot slot) {
        return switch (slot) {
            case Slot.Local(var index, var local) -> frame(index).getValue(local);
            case Slot.InstanceField(var object, var field) -> object.getValue(field);
            case Slot.StaticField(var type, var field) -> type.getValue(field);
            case Slot.Element(var array, var index) -> array.getValue(index);
        };
    }

    private ObjectReference thisObject() {
        var self = frame().thisObject();
        if (self == null) {
            throw new EvaluationException("There is no this in a static method");
        }
        return self;
    }

    private Operand name(String name) {
        var slot = variable(name);
        if (slot != null) {
            return new OfValue(read(slot));
        }
        if (extraNames.containsKey(name)) {
            return new OfValue(extraNames.get(name));
        }
        var type = findType(name, frame().location().declaringType());
        return (type == null) ? new OfPackage(name) : new OfType(type);
    }

    /**
     * The variable a name means in the frame: a local variable, else a field of {@code this}, else a static field of the
     * frame's class; null when it names none.
     */
    private Slot variable(String name) {
        var frame = frame();
        try {
            var local = frame.visibleVariableByName(name);
            if (local != null) {
                return new Slot.Local(frameIndex, local);
            }
        } catch (AbsentInformationException _) {
            // Compiled without local variable names: fields and classes may still match.
        }
        var self = frame.thisObject();
        if (self != null) {
            var field = self.referenceType().fieldByName(name);
            if (field != null) {
                return field.isStatic() ? new Slot.StaticField(self.referenceType(), field) : new Slot.InstanceField(self, field);
            }
        }
        var declaring = frame.location().declaringType();
        var staticField = declaring.fieldByName(name);
        if ((staticField != null) && staticField.isStatic()) {
            return new Slot.StaticField(declaring, staticField);
        }
        return null;
    }

    /**
     * A class named in an expression: nested in the frame's class, in its package, in {@code java.lang}, or the only
     * loaded class of that simple name.
     */
    private ReferenceType findType(String name, ReferenceType declaring) {
        var declaringName = declaring.name();
        var packagePrefix = declaringName.contains(".") ? declaringName.substring(0, declaringName.lastIndexOf('.') + 1) : "";
        for (var candidate : List.of(declaringName + "$" + name, packagePrefix + name, "java.lang." + name)) {
            var found = loaded(candidate);
            if (found != null) {
                return found;
            }
        }
        ReferenceType only = null;
        for (var type : vm.allClasses()) {
            var typeName = type.name();
            if (typeName.endsWith("." + name) || typeName.endsWith("$" + name)) {
                if ((only != null) && !only.equals(type)) {
                    return null;
                }
                only = type;
            }
        }
        return only;
    }

    /**
     * A class by its full name: loaded already, else loaded now through the frame's class's loader, as
     * {@code Class.forName} would there, when methods can be called and the name looks like a class's (it starts with
     * a capital), so that a package name met on the way is not tried as a class.
     */
    private ReferenceType loaded(String name) {
        var types = vm.classesByName(name);
        if (!types.isEmpty()) {
            return types.getFirst();
        }
        var simple = name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
        if (!calls.canCall() || simple.isEmpty() || !Character.isUpperCase(simple.charAt(0))) {
            return null;
        }
        var classes = vm.classesByName("java.lang.Class");
        var forName = classes.isEmpty()
            ? List.<Method>of()
            : classes.getFirst().methodsByName("forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
        if (forName.isEmpty()) {
            return null;
        }
        var loader = frame().location().declaringType().classLoader();
        try {
            var arguments = Arrays.<Value>asList(vm.mirrorOf(name), vm.mirrorOf(true), loader);
            var found = calls.invokeStatic(classes.getFirst(), forName.getFirst(), arguments);
            return (found instanceof ClassObjectReference reference) ? reference.reflectedType() : null;
        } catch (EvaluationException _) {
            // No such class: the name means something else, or nothing.
            return null;
        }
    }

    private Operand field(Operand target, String name) {
        var slot = fieldSlot(target, name);
        if (slot != null) {
            return new OfValue(read(slot));
        }
        return switch (target) {
            case OfValue(ArrayReference array) when name.equals("length") -> new OfValue(vm.mirrorOf(array.length()));
            case OfValue(var value) -> throw new IllegalStateException("Every field of a value has a slot, not " + name + " of " + value);
            case OfType(var type) -> {
                if (name.equals("class")) {
                    yield new OfValue(type.classObject());
                }
                var nested = loaded(type.name() + "$" + name);
                if (nested == null) {
                    throw new EvaluationException(Values.simpleName(type.name()) + " has no static field " + name);
                }
                yield new OfType(nested);
            }
            case OfPackage(var packageName) -> {
                var type = loaded(packageName + "." + name);
                yield (type == null) ? new OfPackage(packageName + "." + name) : new OfType(type);
            }
        };
    }

    /**
     * The field a name after a dot means: of an object (its class's static fields included) or a class's static field;
     * null when the name means no field there: an array's {@code length}, {@code .class}, a nested class or a class of a
     * package.
     */
    private static Slot fieldSlot(Operand target, String name) {
        return switch (target) {
            case OfValue(ArrayReference _) when name.equals("length") -> null;
            case OfValue(ObjectReference object) -> {
                var field = object.referenceType().fieldByName(name);
                if (field == null) {
                    throw new EvaluationException(Values.simpleName(object.referenceType().name()) + " has no field " + name);
                }
                yield field.isStatic() ? new Slot.StaticField(object.referenceType(), field) : new Slot.InstanceField(object, field);
            }
            case OfValue(var value) when value == null -> throw new EvaluationException("NullPointerException: ." + name + " of null");
            case OfValue(var value) -> throw new EvaluationException(value.type().name() + " has no field " + name);
            case OfType(var type) -> {
                var field = name.equals("class") ? null : type.fieldByName(name);
                yield ((field != null) && field.isStatic()) ? new Slot.StaticField(type, field) : null;
            }
            case OfPackage _ -> null;
        };
    }

    private Value element(Value array, Value index) {
        return read(elementSlot(array, index));
    }

    private Slot elementSlot(Value array, Value index) {
        if (!(array instanceof ArrayReference elements)) {
            throw new EvaluationException((array == null) ? "NullPointerException: [] of null" : "Not an array: " + array.type().name());
        }
        var at = (int) asLong(numeric(index, "[]"));
        if ((at < 0) || (at >= elements.length())) {
            throw new EvaluationException("ArrayIndexOutOfBoundsException: index " + at + " for length " + elements.length());
        }
        return new Slot.Element(elements, at);
    }

    private Value call(Expression targetExpression, String name, List<Expression> argumentExpressions) {
        ObjectReference object = null;
        ReferenceType type;
        if (targetExpression == null) {
            var frame = frame();
            object = frame.thisObject();
            type = (object == null) ? frame.location().declaringType() : object.referenceType();
        } else {
            switch (evaluate(targetExpression)) {
                case OfValue(ObjectReference target) -> {
                    object = target;
                    type = target.referenceType();
                }
                case OfValue(var value) when value == null -> throw new EvaluationException("NullPointerException: " + name + "() on null");
                case OfValue(var value) -> throw new EvaluationException("Cannot call " + name + "() on " + value.type().name());
                case OfType(var target) -> type = target;
                case OfPackage(var packageName) -> throw new EvaluationException("Cannot find a variable or class named " + packageName);
            }
        }
        var arguments = new ArrayList<Value>();
        for (var each : argumentExpressions) {
            arguments.add(value(each));
        }
        var staticOnly = object == null;
        var method = choose(type, name, arguments, staticOnly);
        var converted = convert(method, arguments);
        if (method.isStatic()) {
            return calls.invokeStatic(method.declaringType(), method, converted);
        }
        return calls.invoke(object, method, converted);
    }

    /**
     * The method a call means: of those with its name and number of arguments, the one whose parameter types the
     * arguments fit best, exact types counting more than boxing or widening. Variable arity is not handled.
     */
    private Method choose(ReferenceType type, String name, List<Value> arguments, boolean staticOnly) {
        Method best = null;
        var bestScore = -1;
        var named = type.methodsByName(name);
        for (var method : named) {
            if ((staticOnly && !method.isStatic()) || (method.argumentTypeNames().size() != arguments.size())) {
                continue;
            }
            var score = 0;
            var fits = true;
            for (var i = 0; fits && (i < arguments.size()); i++) {
                var fit = fit(arguments.get(i), method.argumentTypeNames().get(i));
                fits = fit >= 0;
                score += fit;
            }
            if (fits && (score > bestScore)) {
                best = method;
                bestScore = score;
            }
        }
        if (best != null) {
            return best;
        }
        var what = staticOnly ? "static method " : "method ";
        if (named.isEmpty()) {
            throw new EvaluationException(Values.simpleName(type.name()) + " has no " + what + name + "()");
        }
        throw new EvaluationException("No " + what + name + "() of " + Values.simpleName(type.name()) + " takes these arguments");
    }

    /**
     * How well a value fits a parameter type: 2 for the same type, 1 by widening, boxing or unboxing, 0 for null into
     * an object, -1 when it does not fit.
     */
    private static int fit(Value value, String parameterType) {
        var primitiveParameter = NUMERIC_RANK.containsKey(parameterType) || parameterType.equals("boolean");
        return switch (value) {
            case null -> primitiveParameter ? -1 : 0;
            case PrimitiveValue primitive -> {
                var type = primitive.type().name();
                if (type.equals(parameterType)) {
                    yield 2;
                }
                if (primitiveParameter) {
                    yield widens(type, parameterType) ? 1 : -1;
                }
                var box = Invocations.BOXES.get(type);
                var boxFits = parameterType.equals(box) ||
                    parameterType.equals("java.lang.Object") ||
                    (parameterType.equals("java.lang.Number") && !type.equals("boolean") && !type.equals("char"));
                yield boxFits ? 1 : -1;
            }
            case ObjectReference object -> {
                if (primitiveParameter) {
                    var unboxed = Invocations.unbox(object);
                    var type = (unboxed == null) ? null : unboxed.type().name();
                    yield ((type != null) && (type.equals(parameterType) || widens(type, parameterType))) ? 1 : -1;
                }
                if (object.referenceType().name().equals(parameterType)) {
                    yield 2;
                }
                yield Invocations.isA(object.referenceType(), parameterType) ? 1 : -1;
            }
            default -> -1;
        };
    }

    private static boolean widens(String from, String to) {
        if (from.equals("boolean") || to.equals("boolean") || to.equals("char")) {
            return false;
        }
        var fromRank = NUMERIC_RANK.get(from);
        var toRank = NUMERIC_RANK.get(to);
        return (fromRank != null) && (toRank != null) && (fromRank < toRank) && !(from.equals("char") && to.equals("short"));
    }

    /**
     * The arguments boxed or unboxed as the chosen method's parameters want; widening is left to the debugger
     * interface, which does it as Java assigns.
     */
    private List<Value> convert(Method method, List<Value> arguments) {
        var converted = new ArrayList<Value>();
        for (var i = 0; i < arguments.size(); i++) {
            var argument = arguments.get(i);
            var parameterType = method.argumentTypeNames().get(i);
            var primitiveParameter = NUMERIC_RANK.containsKey(parameterType) || parameterType.equals("boolean");
            if ((argument instanceof PrimitiveValue primitive) && !primitiveParameter) {
                converted.add(calls.box(primitive));
            } else if ((argument instanceof ObjectReference object) && primitiveParameter) {
                converted.add(Invocations.unbox(object));
            } else {
                converted.add(argument);
            }
        }
        return converted;
    }

    /**
     * A value as a slot of a type takes it: a number widened, or narrowed when nothing is lost (as Java does for
     * constants, so {@code 65} goes into a {@code char} and {@code 7} into a {@code Long}), a {@code double} rounded into
     * a {@code float}, boxed or unboxed. Objects are left for the debugger interface to check against the type.
     */
    private Value assignable(Value value, String typeName) {
        if (NUMERIC_RANK.containsKey(typeName) || typeName.equals("boolean")) {
            var unboxed = (value instanceof ObjectReference object) ? Invocations.unbox(object) : value;
            if (!(unboxed instanceof PrimitiveValue primitive)) {
                throw new EvaluationException("Cannot put " + what(value) + " into " + a(typeName));
            }
            return converted(primitive, typeName);
        }
        if (value instanceof PrimitiveValue primitive) {
            String primitiveOfBox = null;
            for (var entry : Invocations.BOXES.entrySet()) {
                if (entry.getValue().equals(typeName)) {
                    primitiveOfBox = entry.getKey();
                }
            }
            return calls.box((primitiveOfBox == null) ? primitive : converted(primitive, primitiveOfBox));
        }
        return value;
    }

    private PrimitiveValue converted(PrimitiveValue value, String typeName) {
        var from = value.type().name();
        if (from.equals(typeName)) {
            return value;
        }
        if (from.equals("boolean") || typeName.equals("boolean")) {
            throw new EvaluationException("Cannot put " + a(from) + " into " + a(typeName));
        }
        var integral = !from.equals("float") && !from.equals("double");
        var fits = switch (typeName) {
            case "byte" -> integral && (value.longValue() == value.byteValue());
            case "short" -> integral && (value.longValue() == value.shortValue());
            case "char" -> integral && (value.longValue() == value.charValue());
            case "int" -> integral && (value.longValue() == value.intValue());
            case "long" -> integral;
            default -> true;
        };
        if (!fits) {
            throw new EvaluationException(Values.primitiveText(value, true) + " does not fit in " + a(typeName));
        }
        return switch (typeName) {
            case "byte" -> vm.mirrorOf(value.byteValue());
            case "short" -> vm.mirrorOf(value.shortValue());
            case "char" -> vm.mirrorOf(value.charValue());
            case "int" -> vm.mirrorOf(value.intValue());
            case "long" -> vm.mirrorOf(value.longValue());
            case "float" -> vm.mirrorOf(value.floatValue());
            default -> vm.mirrorOf(value.doubleValue());
        };
    }

    /**
     * A value's type with its article, as {@code a String} or {@code an int}; {@code null} for null.
     */
    private static String what(Value value) {
        return (value == null) ? "null" : a(Values.simpleName(value.type().name()));
    }

    private static String a(String name) {
        return ((!name.isEmpty() && ("aeiouAEIOU".indexOf(name.charAt(0)) >= 0)) ? "an " : "a ") + name;
    }

    private Value unary(String operator, Value operand) {
        return switch (operator) {
            case "!" -> vm.mirrorOf(!isTrue(operand, "!"));
            case "+" -> promoted(numeric(operand, "+"));
            case "-" -> {
                var number = promoted(numeric(operand, "-"));
                yield switch (number) {
                    case DoubleValue value -> vm.mirrorOf(-value.value());
                    case FloatValue value -> vm.mirrorOf(-value.value());
                    case LongValue value -> vm.mirrorOf(-value.value());
                    default -> vm.mirrorOf(-number.intValue());
                };
            }
            default -> throw new EvaluationException("Unknown operator " + operator);
        };
    }

    private Value binary(String operator, Expression leftExpression, Expression rightExpression) {
        if (operator.equals("&&") || operator.equals("||")) {
            var left = isTrue(value(leftExpression), operator);
            if (operator.equals("&&") ? !left : left) {
                return vm.mirrorOf(left);
            }
            return vm.mirrorOf(isTrue(value(rightExpression), operator));
        }
        var left = value(leftExpression);
        var right = value(rightExpression);
        if (operator.equals("+") && ((left instanceof StringReference) || (right instanceof StringReference))) {
            return vm.mirrorOf(calls.text(left) + calls.text(right));
        }
        if (operator.equals("==") || operator.equals("!=")) {
            var same = same(left, right);
            return vm.mirrorOf(operator.equals("==") == same);
        }
        var a = numeric(left, operator);
        var b = numeric(right, operator);
        var wide = widest(a, b);
        return switch (operator) {
            case "<", ">", "<=", ">=" -> vm.mirrorOf(compare(operator, a, b, wide));
            default -> arithmetic(operator, a, b, wide);
        };
    }

    private boolean same(Value left, Value right) {
        if ((left instanceof PrimitiveValue) && (right instanceof PrimitiveValue)) {
            if ((left instanceof BooleanValue a) && (right instanceof BooleanValue b)) {
                return a.value() == b.value();
            }
            var a = (PrimitiveValue) left;
            var b = (PrimitiveValue) right;
            return compare("==", a, b, widest(a, b));
        }
        if ((left instanceof PrimitiveValue primitive) && (right instanceof ObjectReference object)) {
            var unboxed = Invocations.unbox(object);
            return (unboxed != null) && same(primitive, unboxed);
        }
        if ((left instanceof ObjectReference) && (right instanceof PrimitiveValue)) {
            return same(right, left);
        }
        return (left == null) ? (right == null) : left.equals(right);
    }

    private static boolean compare(String operator, PrimitiveValue a, PrimitiveValue b, String wide) {
        var order = switch (wide) {
            case "double", "float" -> Double.compare(a.doubleValue(), b.doubleValue());
            default -> Long.compare(asLong(a), asLong(b));
        };
        if (wide.equals("double") || wide.equals("float")) {
            // Java's comparisons are false when either side is NaN.
            if (Double.isNaN(a.doubleValue()) || Double.isNaN(b.doubleValue())) {
                return operator.equals("!=");
            }
        }
        return switch (operator) {
            case "<" -> order < 0;
            case ">" -> order > 0;
            case "<=" -> order <= 0;
            case ">=" -> order >= 0;
            default -> order == 0;
        };
    }

    private Value arithmetic(String operator, PrimitiveValue a, PrimitiveValue b, String wide) {
        return switch (wide) {
            case "double" -> vm.mirrorOf(doubles(operator, a.doubleValue(), b.doubleValue()));
            case "float" -> vm.mirrorOf((float) doubles(operator, a.floatValue(), b.floatValue()));
            case "long" -> vm.mirrorOf(longs(operator, asLong(a), asLong(b)));
            default -> vm.mirrorOf((int) longs(operator, asLong(a), asLong(b)));
        };
    }

    private static double doubles(String operator, double a, double b) {
        return switch (operator) {
            case "+" -> a + b;
            case "-" -> a - b;
            case "*" -> a * b;
            case "/" -> a / b;
            case "%" -> a % b;
            default -> throw new EvaluationException("Unknown operator " + operator);
        };
    }

    private static long longs(String operator, long a, long b) {
        if ((operator.equals("/") || operator.equals("%")) && (b == 0)) {
            throw new EvaluationException("ArithmeticException: / by zero");
        }
        return switch (operator) {
            case "+" -> a + b;
            case "-" -> a - b;
            case "*" -> a * b;
            case "/" -> a / b;
            case "%" -> a % b;
            default -> throw new EvaluationException("Unknown operator " + operator);
        };
    }

    /**
     * The type both sides are promoted to: {@code double}, {@code float}, {@code long}, else {@code int}.
     */
    private static String widest(PrimitiveValue a, PrimitiveValue b) {
        for (var type : List.of("double", "float", "long")) {
            if (a.type().name().equals(type) || b.type().name().equals(type)) {
                return type;
            }
        }
        return "int";
    }

    private static long asLong(PrimitiveValue value) {
        return value.longValue();
    }

    private PrimitiveValue promoted(PrimitiveValue value) {
        return switch (value) {
            case ByteValue _, ShortValue _, CharValue _ -> vm.mirrorOf((int) asLong(value));
            default -> value;
        };
    }

    private static PrimitiveValue numeric(Value value, String operator) {
        var unboxed = (value instanceof ObjectReference object) ? Invocations.unbox(object) : value;
        if (!(unboxed instanceof PrimitiveValue primitive) || (unboxed instanceof BooleanValue)) {
            var what = (value == null) ? "null" : value.type().name();
            throw new EvaluationException("Operator " + operator + " needs numbers, not " + what);
        }
        return primitive;
    }

    private static boolean isTrue(Value value, String operator) {
        var unboxed = (value instanceof ObjectReference object) ? Invocations.unbox(object) : value;
        if (unboxed instanceof BooleanValue bool) {
            return bool.value();
        }
        var what = (value == null) ? "null" : value.type().name();
        throw new EvaluationException("Operator " + operator + " needs a boolean, not " + what);
    }

    private Value mirror(Object literal) {
        return switch (literal) {
            case null -> null;
            case Integer value -> vm.mirrorOf(value);
            case Long value -> vm.mirrorOf(value);
            case Double value -> vm.mirrorOf(value);
            case Float value -> vm.mirrorOf(value);
            case Boolean value -> vm.mirrorOf(value);
            case Character value -> vm.mirrorOf(value);
            case String value -> vm.mirrorOf(value);
            default -> throw new EvaluationException("Unknown literal " + literal);
        };
    }
}
