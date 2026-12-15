package decaf4j.debug;

import com.sun.jdi.ArrayType;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.ClassType;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InterfaceType;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.InvocationException;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Calls methods in the program being debugged, in the thread it stopped in, while every other thread stays
 * suspended. While a call runs, {@code calling} is set, so the session lets breakpoints the call passes go by instead
 * of stopping inside it. Without a thread (when the program was paused rather than stopped by an event) nothing can be
 * called, and values are shown from their fields alone.
 */
final class Invocations {

    /**
     * The box class of each primitive type, and back.
     */
    static final Map<String, String> BOXES = Map.of(
        "boolean", "java.lang.Boolean",
        "byte", "java.lang.Byte",
        "char", "java.lang.Character",
        "short", "java.lang.Short",
        "int", "java.lang.Integer",
        "long", "java.lang.Long",
        "float", "java.lang.Float",
        "double", "java.lang.Double"
    );

    private final VirtualMachine vm;
    private final ThreadReference thread;
    private final AtomicBoolean calling;

    Invocations(VirtualMachine vm, ThreadReference thread, AtomicBoolean calling) {
        this.vm = vm;
        this.thread = thread;
        this.calling = calling;
    }

    VirtualMachine vm() {
        return vm;
    }

    /**
     * Whether methods can be called: the thread was stopped by a breakpoint or a step.
     */
    boolean canCall() {
        return thread != null;
    }

    /**
     * Calls a method on an object, choosing the implementation by the object's class, as Java does.
     */
    Value invoke(ObjectReference target, Method method, List<? extends Value> arguments) {
        requireThread();
        calling.set(true);
        try {
            return target.invokeMethod(thread, method, arguments, ObjectReference.INVOKE_SINGLE_THREADED);
        } catch (InvocationException e) {
            throw new EvaluationException(method.name() + "() threw " + describe(e.exception()), e);
        } catch (InvalidTypeException | ClassNotLoadedException e) {
            throw new EvaluationException("Cannot pass these arguments to " + method.name() + "(): " + e.getMessage(), e);
        } catch (IncompatibleThreadStateException e) {
            throw new EvaluationException("Methods can only be called in a thread stopped at a breakpoint or by a step", e);
        } finally {
            calling.set(false);
        }
    }

    /**
     * Calls a static method of a class or an interface.
     */
    Value invokeStatic(ReferenceType type, Method method, List<? extends Value> arguments) {
        requireThread();
        calling.set(true);
        try {
            return switch (type) {
                case ClassType classType -> classType.invokeMethod(thread, method, arguments, ObjectReference.INVOKE_SINGLE_THREADED);
                case InterfaceType interfaceType -> interfaceType.invokeMethod(
                    thread,
                    method,
                    arguments,
                    ObjectReference.INVOKE_SINGLE_THREADED
                );
                default -> throw new EvaluationException(type.name() + " has no static methods");
            };
        } catch (InvocationException e) {
            throw new EvaluationException(method.name() + "() threw " + describe(e.exception()), e);
        } catch (InvalidTypeException | ClassNotLoadedException e) {
            throw new EvaluationException("Cannot pass these arguments to " + method.name() + "(): " + e.getMessage(), e);
        } catch (IncompatibleThreadStateException e) {
            throw new EvaluationException("Methods can only be called in a thread stopped at a breakpoint or by a step", e);
        } finally {
            calling.set(false);
        }
    }

    /**
     * Calls a method that takes no arguments, such as {@code size()} or {@code toString()}; null when the object's class
     * has none of that name.
     */
    Value invokeNoArguments(ObjectReference target, String name, String signature) {
        var methods = target.referenceType().methodsByName(name, signature);
        if (methods.isEmpty()) {
            return null;
        }
        return invoke(target, methods.getFirst(), List.of());
    }

    /**
     * A primitive value boxed in the program, as Java boxes it to pass it where an object is wanted.
     */
    Value box(PrimitiveValue value) {
        var primitive = value.type().name();
        var boxName = BOXES.get(primitive);
        var boxes = vm.classesByName(boxName);
        if (boxes.isEmpty()) {
            throw new EvaluationException(boxName + " is not loaded, so " + value + " cannot be boxed");
        }
        var box = boxes.getFirst();
        var valueOf = box.methodsByName("valueOf").stream()
            .filter(method -> method.argumentTypeNames().equals(List.of(primitive)))
            .findFirst()
            .orElseThrow(() -> new EvaluationException(boxName + " has no valueOf(" + primitive + ")"));
        return invokeStatic(box, valueOf, List.of(value));
    }

    /**
     * The primitive inside a box object, or null when the object is not a box.
     */
    static PrimitiveValue unbox(ObjectReference object) {
        if (!BOXES.containsValue(object.referenceType().name())) {
            return null;
        }
        var field = object.referenceType().fieldByName("value");
        return (field == null) ? null : (PrimitiveValue) object.getValue(field);
    }

    /**
     * The text Java's string concatenation makes of a value: {@code toString()} for objects, when it can be called.
     */
    String text(Value value) {
        return switch (value) {
            case null -> "null";
            case StringReference string -> string.value();
            case PrimitiveValue primitive -> Values.primitiveText(primitive, false);
            case ObjectReference object -> {
                if (!canCall()) {
                    yield Values.text(object, this);
                }
                var text = invokeNoArguments(object, "toString", "()Ljava/lang/String;");
                yield (text instanceof StringReference string) ? string.value() : "null";
            }
            default -> value.toString();
        };
    }

    /**
     * Whether values of a type can be used where {@code typeName} is wanted: the type itself, a superclass or an
     * interface it implements, or {@code Object}.
     */
    static boolean isA(ReferenceType type, String typeName) {
        if (typeName.equals("java.lang.Object") || type.name().equals(typeName)) {
            return true;
        }
        return switch (type) {
            case ClassType classType -> {
                if ((classType.superclass() != null) && isA(classType.superclass(), typeName)) {
                    yield true;
                }
                yield classType.interfaces().stream().anyMatch(each -> isA(each, typeName));
            }
            case InterfaceType interfaceType -> interfaceType.superinterfaces().stream().anyMatch(each -> isA(each, typeName));
            case ArrayType _ -> typeName.equals("java.lang.Cloneable") || typeName.equals("java.io.Serializable");
            default -> false;
        };
    }

    private void requireThread() {
        if (thread == null) {
            throw new EvaluationException("Methods can only be called in a thread stopped at a breakpoint or by a step, not after Pause");
        }
    }

    /**
     * An exception the program threw, as a stack trace's first line shows it.
     */
    private static String describe(ObjectReference exception) {
        var type = exception.referenceType();
        var field = type.fieldByName("detailMessage");
        var message = (field == null) ? null : exception.getValue(field);
        var name = type.name();
        return (message instanceof StringReference text) ? name + ": " + text.value() : name;
    }
}
