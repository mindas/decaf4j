package decaf4j.buildtools;

import decaf4j.models.Library;
import java.nio.file.Path;
import java.util.List;

/**
 * Reads what decaf4j's Gradle init script ({@code resources/decaf4j/buildtools/libraries.gradle}) writes: one line per
 * library and configuration, tab-separated as configuration, group, name, version, jar and sources jar (empty when
 * there is none), and problems as lines starting with {@code !}.
 */
final class GradleOutput {

    private GradleOutput() {
    }

    /**
     * Adds the libraries of one project's report to {@code libraries}, and its problems to {@code problems}.
     */
    static void read(String text, Libraries libraries, List<String> problems) {
        for (var line : text.lines().toList()) {
            if (line.startsWith("!")) {
                problems.add(line.substring(1).strip());
                continue;
            }
            var fields = line.split("\t", -1);
            if (fields.length != 6) {
                continue;
            }
            var library = new Library(
                fields[1],
                fields[2],
                fields[3],
                null,
                scopeOf(fields[0]),
                Path.of(fields[4]),
                fields[5].isEmpty() ? null : Path.of(fields[5])
            );
            libraries.add(library);
        }
    }

    /**
     * The Maven scope closest to a Gradle configuration: test configurations are test, runtime-only ones runtime.
     */
    static Library.Scope scopeOf(String configuration) {
        if (configuration.startsWith("test")) {
            return Library.Scope.TEST;
        }
        if (configuration.startsWith("runtime")) {
            return Library.Scope.RUNTIME;
        }
        return Library.Scope.COMPILE;
    }
}
