package decaf4j.models;

import java.nio.file.Path;
import java.util.List;

/**
 * A library a Maven or Gradle build puts on the classpath, or the user adds to a project: its coordinates, the widest
 * scope it is used in, its jar in the build tool's cache, and its sources jar there, or null when the library publishes
 * none.
 */
public value record Library(String group,
                            String artifact,
                            String version,
                            String classifier,
                            Scope scope,
                            Path jar,
                            Path sources) {

    /**
     * Where a library is needed, narrowest last. When a library is used in several places it keeps the widest.
     */
    public enum Scope {
        COMPILE("compile"),
        PROVIDED("provided"),
        RUNTIME("runtime"),
        SYSTEM("system"),
        TEST("test");

        private final String label;

        Scope(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        /**
         * The scope a name stands for, as Maven writes it; null for anything else.
         */
        public static Scope of(String name) {
            for (var scope : values()) {
                if (scope.label.equals(name)) {
                    return scope;
                }
            }
            return null;
        }

        public Scope widest(Scope other) {
            return (other.ordinal() < ordinal()) ? other : this;
        }
    }

    /**
     * A jar file the user added to a project, which has no coordinates: its group and version are empty, and its
     * artifact is the file's name.
     */
    public static Library file(Path jar, Path sources) {
        return new Library("", jar.getFileName().toString(), "", null, Scope.COMPILE, jar, sources);
    }

    /**
     * Whether the library is a jar file the user added, rather than an artifact with coordinates.
     */
    public boolean isFile() {
        return group.isEmpty() && version.isEmpty();
    }

    /**
     * {@code group:artifact:version}, with the classifier at the end when there is one; a jar file's path.
     */
    public String coordinates() {
        if (isFile()) {
            return jar.toString();
        }
        var base = group + ":" + artifact + ":" + version;
        return (classifier == null) ? base : base + ":" + classifier;
    }

    public boolean hasSources() {
        return sources != null;
    }

    public Library withScope(Scope newScope) {
        return new Library(group, artifact, version, classifier, newScope, jar, sources);
    }

    public Library withSources(Path newSources) {
        return new Library(group, artifact, version, classifier, scope, jar, newSources);
    }

    /**
     * Sorts libraries by coordinates, as the project tree lists them.
     */
    public static List<Library> sorted(List<Library> libraries) {
        return libraries.stream().sorted((a, b) -> a.coordinates().compareToIgnoreCase(b.coordinates())).toList();
    }
}
