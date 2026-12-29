package decaf4j.analysis;

/**
 * Finds the source of library classes, which javac reads as class files without their documentation and, often, without
 * their parameters' names.
 */
public interface SourceLookup {

    /**
     * Finds nothing.
     */
    SourceLookup NONE = _ -> null;

    /**
     * The text of the file that declares a top-level class of a library or the JDK, by its qualified name; null when the
     * library has no sources.
     */
    String source(String qualifiedName);
}
