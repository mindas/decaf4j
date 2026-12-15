package decaf4j.debug;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ArrayType;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;

/**
 * Where a value shown by the debugger is kept, so that it can be changed: a local variable of a frame, an object's
 * field, a class's static field, or an array element. A value worked out by an expression, or an element of a
 * collection (read through {@code toArray()}, a copy), has no slot.
 */
public sealed interface Slot {

    /**
     * The type a value put here must have, as Java names it: {@code int}, {@code java.lang.String}.
     */
    String typeName();

    /**
     * Whether a value can be put here: not into a {@code final} field, which includes every field of a record and of a
     * value object.
     */
    default boolean canSet() {
        return true;
    }

    /**
     * A local variable or argument of the frame at {@code frameIndex} of the stopped thread.
     */
    value record Local(int frameIndex, LocalVariable variable) implements Slot {

        @Override
        public String typeName() {
            return variable.typeName();
        }
    }

    value record InstanceField(ObjectReference object, Field field) implements Slot {

        @Override
        public String typeName() {
            return field.typeName();
        }

        @Override
        public boolean canSet() {
            return !field.isFinal();
        }
    }

    /**
     * A static field; only a class's can be set, as an interface's fields are all final.
     */
    value record StaticField(ReferenceType type, Field field) implements Slot {

        @Override
        public String typeName() {
            return field.typeName();
        }

        @Override
        public boolean canSet() {
            return (type instanceof ClassType) && !field.isFinal();
        }
    }

    value record Element(ArrayReference array, int index) implements Slot {

        @Override
        public String typeName() {
            return ((ArrayType) array.referenceType()).componentTypeName();
        }
    }
}
