package decaf4j.buildtools;

import decaf4j.models.Library;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;

/**
 * Reads what decaf4j's sbt command ({@code resources/decaf4j/buildtools/sbt-libraries.scala}) writes, tab-separated:
 * <ul>
 *   <li>{@code library}, the configuration (compile, runtime or test), the organization, name and revision, and the
 *       jar, for each library of each project's classpath;</li>
 *   <li>{@code file}, the configuration and the file, for a classpath entry with no coordinates: a jar of the
 *       project's own {@code lib} folder, or a sibling project's classes;</li>
 *   <li>{@code sources}, the organization, name and revision, and the sources jar, for each sources jar sbt
 *       downloaded;</li>
 *   <li>problems, as lines starting with {@code !}.</li>
 * </ul>
 */
final class SbtOutput {

    private SbtOutput() {
    }

    /**
     * The libraries of a report, each once with its widest scope and its sources jar, and its problems added to
     * {@code problems}. A library whose sources sbt did not report is given the sources jar beside its jar, when there
     * is one, as in Coursier's cache and Ivy's.
     */
    static List<Library> libraries(String text, List<String> problems) {
        var sources = new HashMap<String, Path>();
        for (var line : text.lines().toList()) {
            var fields = line.split("\t", -1);
            if ((fields.length == 5) && fields[0].equals("sources")) {
                sources.put(fields[1] + ":" + fields[2] + ":" + fields[3], Path.of(fields[4]));
            }
        }
        var libraries = new Libraries();
        for (var line : text.lines().toList()) {
            if (line.startsWith("!")) {
                problems.add(line.substring(1).strip());
                continue;
            }
            var fields = line.split("\t", -1);
            if ((fields.length == 6) && fields[0].equals("library")) {
                var jar = Path.of(fields[5]);
                var known = sources.get(fields[2] + ":" + fields[3] + ":" + fields[4]);
                var library = new Library(
                    fields[2],
                    fields[3],
                    fields[4],
                    null,
                    scopeOf(fields[1]),
                    jar,
                    (known != null) ? known : sourcesBeside(jar)
                );
                libraries.add(library);
            } else if ((fields.length == 3) && fields[0].equals("file") && fields[2].endsWith(".jar")) {
                // A sibling project's classes are a folder, which is the project's own code rather than a library.
                var jar = Path.of(fields[2]);
                libraries.add(Library.file(jar, sourcesBeside(jar)).withScope(scopeOf(fields[1])));
            }
        }
        return libraries.list();
    }

    /**
     * The scope of an sbt configuration's classpath.
     */
    static Library.Scope scopeOf(String configuration) {
        return switch (configuration) {
            case "test" -> Library.Scope.TEST;
            case "runtime" -> Library.Scope.RUNTIME;
            default -> Library.Scope.COMPILE;
        };
    }

    /**
     * The sources jar a cache keeps beside a jar: {@code name-1.0-sources.jar} in the same folder (Coursier's and
     * Maven's layout), or in the {@code srcs} folder beside the {@code jars} one (Ivy's); null when there is none.
     */
    static Path sourcesBeside(Path jar) {
        var name = jar.getFileName().toString();
        if (!name.endsWith(".jar")) {
            return null;
        }
        var sourcesName = name.substring(0, name.length() - ".jar".length()) + "-sources.jar";
        var folder = jar.getParent();
        if (folder == null) {
            return null;
        }
        var next = folder.resolve(sourcesName);
        if (Files.isRegularFile(next)) {
            return next;
        }
        if ((folder.getFileName() != null) && folder.getFileName().toString().equals("jars") && (folder.getParent() != null)) {
            var ivy = folder.getParent().resolve("srcs").resolve(sourcesName);
            if (Files.isRegularFile(ivy)) {
                return ivy;
            }
        }
        return null;
    }
}
