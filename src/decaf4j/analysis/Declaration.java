package decaf4j.analysis;

import decaf4j.models.Pos;
import java.nio.file.Path;

/**
 * Where something a name refers to is declared, as javac resolved it.
 */
public sealed interface Declaration permits Declaration.InSource, Declaration.InLibrary {

    /**
     * What it is, for the status bar: its kind, name and, for a member, its type, as {@code method print(String) in Shop}.
     */
    String description();

    /**
     * Declared in a source file javac read: the project's, or one open in the editor; {@code pos} is at its name.
     */
    value record InSource(Path file, Pos pos, String description) implements Declaration {
    }

    /**
     * Declared in a library or the JDK, which javac read as class files: the top-level type it is in, by its qualified
     * name, and the name of the member or nested type, or null for the type itself.
     */
    value record InLibrary(String type, String member, String description) implements Declaration {
    }
}
