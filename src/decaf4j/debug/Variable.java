package decaf4j.debug;

import com.sun.jdi.ReferenceType;
import com.sun.jdi.Value;

/**
 * A row of the variables view: a local variable, a field, an array element, the result of an expression, or a
 * message such as an evaluation's error. {@code text} is the value as shown; {@code value} is the program's value it
 * stands for (null for Java's {@code null} and for messages), and {@code statics} the class whose static fields a
 * "static" row opens onto. A row with children is {@code expandable}; they are fetched when it is opened.
 *
 * <p>{@code slot} is where the value is kept, null when it is kept nowhere it can be changed; {@code literal} is the
 * value written as Java would write it, to start editing from: {@code "it\n"}, {@code 'c'}, {@code 42}, {@code null},
 * or an empty text for an object, which no literal writes.
 */
public value record Variable(String name,
                             String type,
                             String text,
                             Value value,
                             ReferenceType statics,
                             Slot slot,
                             String literal,
                             boolean expandable,
                             boolean error) {

    /**
     * A row that only says something, such as why there are no variables or what an evaluation threw.
     */
    public static Variable message(String name, String text, boolean error) {
        return new Variable(name, "", text, null, null, null, "", false, error);
    }

    /**
     * Whether the value can be changed: it is kept in a variable, a field that is not final, or an array element.
     */
    public boolean canSet() {
        return (slot != null) && slot.canSet();
    }
}
