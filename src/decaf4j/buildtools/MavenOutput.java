package decaf4j.buildtools;

import decaf4j.models.Library;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Reads the file that the pinned maven-dependency-plugin writes for its {@code sources} and {@code list} goals with
 * {@code outputAbsoluteArtifactFilename}. Each module adds sections headed "The following files have been resolved:"
 * (or "have NOT been resolved:", which are skipped), with one artifact per line:
 *
 * <pre>
 *    group:artifact:type:version:scope:/path/to/artifact.jar -- module name
 *    group:artifact:type:classifier:version:scope:/path/to/artifact.jar
 *    group:artifact:jar:sources:version:/path/to/artifact-sources.jar
 * </pre>
 *
 * The sources goal lists sources jars without a scope. A sibling module of the build shows up with its classes folder
 * instead of a jar and is not a library.
 */
final class MavenOutput {

    private static final String RESOLVED = "The following files have been resolved:";
    private static final String NOT_RESOLVED = "The following files have NOT been resolved:";
    private static final String MODULE_SUFFIX = " -- module ";

    private MavenOutput() {
    }

    /**
     * An artifact line taken apart; {@code scope} is null for a sources jar.
     */
    value record Artifact(String group,
                          String artifact,
                          String type,
                          String classifier,
                          String version,
                          Library.Scope scope,
                          Path file) {
    }

    static List<Library> libraries(String text) {
        var binaries = new Libraries();
        var sources = new HashMap<String, Path>();
        for (var artifact : artifacts(text)) {
            var file = artifact.file().toString();
            if ("sources".equals(artifact.classifier()) && (artifact.scope() == null)) {
                sources.put(artifact.group() + ":" + artifact.artifact() + ":" + artifact.version(), artifact.file());
            } else if ((artifact.scope() != null) && file.endsWith(".jar")) {
                var library = new Library(
                    artifact.group(),
                    artifact.artifact(),
                    artifact.version(),
                    artifact.classifier(),
                    artifact.scope(),
                    artifact.file(),
                    null
                );
                binaries.add(library);
            }
        }
        return binaries.list().stream()
            .map(library -> (library.classifier() != null) ?
                library :
                library.withSources(sources.get(library.group() + ":" + library.artifact() + ":" + library.version())))
            .toList();
    }

    static List<Artifact> artifacts(String text) {
        var found = new ArrayList<Artifact>();
        var inResolved = false;
        for (var raw : text.lines().toList()) {
            var line = raw.strip();
            if (line.equals(RESOLVED)) {
                inResolved = true;
                continue;
            }
            if (line.equals(NOT_RESOLVED) || line.isEmpty()) {
                // A section ends at a blank line or the next heading.
                inResolved = false;
                continue;
            }
            if (!inResolved || line.equals("none")) {
                continue;
            }
            var artifact = parse(line);
            if (artifact != null) {
                found.add(artifact);
            }
        }
        return found;
    }

    /**
     * Takes one artifact line apart, or returns null when it is not one. The file path may itself contain colons (a
     * Windows drive), so the fields are found by position and by where the scope is.
     */
    static Artifact parse(String line) {
        var suffix = line.indexOf(MODULE_SUFFIX);
        var text = (suffix < 0) ? line : line.substring(0, suffix);
        var parts = text.split(":", -1);
        if (parts.length < 6) {
            return null;
        }
        String classifier;
        String version;
        Library.Scope scope;
        int pathStart;
        if (Library.Scope.of(parts[4]) != null) {
            classifier = null;
            version = parts[3];
            scope = Library.Scope.of(parts[4]);
            pathStart = 5;
        } else if ((parts.length >= 7) && (Library.Scope.of(parts[5]) != null)) {
            classifier = parts[3];
            version = parts[4];
            scope = Library.Scope.of(parts[5]);
            pathStart = 6;
        } else {
            classifier = parts[3];
            version = parts[4];
            scope = null;
            pathStart = 5;
        }
        var path = String.join(":", List.of(parts).subList(pathStart, parts.length));
        if (path.isEmpty()) {
            return null;
        }
        return new Artifact(parts[0], parts[1], parts[2], classifier, version, scope, Path.of(path));
    }
}
