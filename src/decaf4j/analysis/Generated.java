package decaf4j.analysis;

import decaf4j.models.Pos;
import java.nio.file.Path;

/**
 * Code written for the user: the changes that put it in, and where in a file, as it is after them, the user goes on from.
 */
public value record Generated(Refactoring refactoring, Path file, Pos caret) {

    public String title() {
        return refactoring.title();
    }
}
