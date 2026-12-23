package decaf4j.profile;

import java.util.ArrayList;
import java.util.List;

/**
 * A class in a heap dump: its fields, and how its instances are laid out in the file.
 *
 * <p>Identity class: it is one class of one dump, filled in as the dump is read.
 */
public final class HeapClass {

    /**
     * The type of a field that holds a reference, as HPROF numbers them.
     */
    static final int REFERENCE = 2;

    /**
     * A field of an instance: where its value starts, counted from the instance's first field.
     */
    value record Field(String name, int type, int offset) {
    }

    /**
     * A static field, or an entry without a name for something else the class refers to, and where its value is in the
     * file.
     */
    value record StaticField(String name, int type, long position) {
    }

    final int number;
    final long id;
    final String name;
    final long superId;
    final List<StaticField> statics;

    /**
     * The fields its instances have, its own first and then those it inherits, as the file has them.
     */
    final List<Field> fields = new ArrayList<>();

    /**
     * The fields it declares, with their offsets counted from the first of them.
     */
    final List<Field> declared;

    /**
     * The bytes an instance takes in memory; 0 for an array's class, whose instances differ.
     */
    int instanceSize;

    /**
     * Whether it is a weak, soft, phantom or final reference, whose {@code referent} doesn't keep an object in memory.
     */
    boolean weak;

    /**
     * The object standing for the class, or -1.
     */
    int object = -1;

    HeapClass(int number, long id, String name, long superId, List<StaticField> statics, List<Field> declared) {
        this.number = number;
        this.id = id;
        this.name = name;
        this.superId = superId;
        this.statics = List.copyOf(statics);
        this.declared = List.copyOf(declared);
    }

    /**
     * The name as Java writes it: {@code java.lang.String}, {@code byte[]}.
     */
    public String name() {
        return name;
    }

    /**
     * The first field with that name, or null.
     */
    Field field(String fieldName) {
        for (var field : fields) {
            if (field.name().equals(fieldName)) {
                return field;
            }
        }
        return null;
    }

    /**
     * The bytes a value of an HPROF type takes in the file; 0 for a type HPROF doesn't have.
     */
    static int sizeOf(int type, int idSize) {
        return switch (type) {
            case REFERENCE -> idSize;
            case 4, 8 -> 1;
            case 5, 9 -> 2;
            case 6, 10 -> 4;
            case 7, 11 -> 8;
            default -> 0;
        };
    }

    static String typeName(int type) {
        return switch (type) {
            case 4 -> "boolean";
            case 5 -> "char";
            case 6 -> "float";
            case 7 -> "double";
            case 8 -> "byte";
            case 9 -> "short";
            case 10 -> "int";
            case 11 -> "long";
            default -> "Object";
        };
    }

    /**
     * A class's name in a dump ({@code java/lang/String}, {@code [I}, {@code [Ljava/lang/String;}) as Java writes it.
     */
    static String javaName(String name) {
        var dimensions = 0;
        while ((dimensions < name.length()) && (name.charAt(dimensions) == '[')) {
            dimensions++;
        }
        var element = name.substring(dimensions).replace('/', '.');
        if (dimensions == 0) {
            return element;
        }
        var plain = switch (element) {
            case "Z" -> "boolean";
            case "C" -> "char";
            case "F" -> "float";
            case "D" -> "double";
            case "B" -> "byte";
            case "S" -> "short";
            case "I" -> "int";
            case "J" -> "long";
            default -> (element.startsWith("L") && element.endsWith(";")) ? element.substring(1, element.length() - 1) : element;
        };
        return plain + "[]".repeat(dimensions);
    }
}
