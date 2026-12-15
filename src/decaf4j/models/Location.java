package decaf4j.models;

import java.nio.file.Path;

/**
 * A position in a file: a navigation target or an entry in the back/forward history.
 */
public value record Location(Path file, Pos pos) {
}
