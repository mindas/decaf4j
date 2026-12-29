package decaf4j.analysis;

import decaf4j.models.Pos;
import java.util.List;

/**
 * What a call being typed can take: the methods or constructors it may be of, in the order to show them, and the argument
 * the caret is in, counted from 0. {@code open} is where the call's {@code (} is.
 */
public value record ParameterInfo(Pos open, int index, List<Choice> choices) {

    /**
     * One of the methods: its parameters, the type it gives (empty for a constructor), whether its last parameter takes
     * any number of arguments, whether the arguments typed so far fit it, and whether it is deprecated.
     */
    public value record Choice(String name, List<Parameter> parameters, String result, boolean varargs, boolean fits, boolean deprecated) {

        public Choice {
            parameters = List.copyOf(parameters);
        }

        /**
         * The parameter an argument is for, or -1 when it has none for it.
         */
        public int parameterAt(int index) {
            if (index < parameters.size()) {
                return index;
            }
            return varargs ? parameters.size() - 1 : -1;
        }
    }

    /**
     * A parameter: its type as written in short, its name, empty when nothing gives it, and what its documentation says
     * of it, as HTML, or null.
     */
    public value record Parameter(String type, String name, String documentation) {
    }

    public ParameterInfo {
        choices = List.copyOf(choices);
    }
}
