package decaf4j.analysis;

import decaf4j.models.Pos;
import java.nio.file.Path;
import java.util.List;

/**
 * One step of a value's data flow, as IntelliJ IDEA's Analyze Data Flow to Here and from Here show it: the variable,
 * method or expression at a place, and the places its value comes from or goes to. A tree of them is built a step at a
 * time, by asking for each place's own step.
 *
 * <p>To here, a variable's value comes from its initializer, what is assigned to it, and for a parameter the arguments
 * of the calls; a method's from its {@code return}s; a conditional's from its two branches. From here, a variable's
 * value goes to where it is read; a read value to the variable it is assigned to, the parameter it is passed to, or,
 * returned, to where the method is called.
 */
public value record DataFlow(String description, Place subject, List<Place> places) {

    /**
     * Which way a step goes: to where the value at a place came from, or to where it goes.
     */
    public enum Direction {
        TO_HERE,
        FROM_HERE
    }

    /**
     * A place in the flow: the text from {@code start} to {@code end} in a file (an expression, or a variable's name
     * where it is declared) and its line. {@code leaf} when the flow ends there: to here, a value made there (a literal,
     * a new object, a calculation) or one the sources do not tell more of (a library method's result); from here, a
     * value used there without going on to a variable, a parameter or a caller.
     */
    public value record Place(Path file, Pos start, Pos end, String line, boolean leaf) {
    }
}
