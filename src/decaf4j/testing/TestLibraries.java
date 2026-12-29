package decaf4j.testing;

import decaf4j.buildtools.ProjectLibraries;
import decaf4j.models.ProjectSettings.MavenLibrary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * What the JUnit Platform needs beside what a project's tests are compiled with: its launcher, and JUnit Jupiter's engine
 * where a project names only its API. Maven and Gradle add them as they run tests, so they are seldom on the classpath a
 * build gives; they are added here, in the version of the platform that is there, from the cache its jars are in, or
 * else by Maven.
 */
public final class TestLibraries {

    private static final Pattern PLATFORM = Pattern.compile("junit-platform-(?:commons|engine)-(\\d.*)\\.jar");
    private static final Pattern JUPITER = Pattern.compile("junit-jupiter-api-(\\d.*)\\.jar");

    private value record Artifact(String group, String name, String version) {

        String jar() {
            return name + "-" + version + ".jar";
        }
    }

    private TestLibraries() {
    }

    /**
     * The jars to add to a classpath so that its tests can run; none when it has all it needs, or no JUnit Platform.
     * {@code progress} gets Maven's output, when it is asked. Throws when a jar can be got nowhere.
     */
    public static List<Path> missing(List<Path> classpath, ProjectLibraries maven, Consumer<String> progress) throws IOException {
        var platform = find(classpath, PLATFORM);
        if (platform == null) {
            return List.of();
        }
        var version = version(platform, PLATFORM);
        var wanted = new ArrayList<Artifact>();
        if (!has(classpath, "junit-platform-launcher-")) {
            wanted.add(new Artifact("org.junit.platform", "junit-platform-launcher", version));
        }
        if (!has(classpath, "junit-platform-engine-")) {
            wanted.add(new Artifact("org.junit.platform", "junit-platform-engine", version));
        }
        var jupiter = find(classpath, JUPITER);
        if ((jupiter != null) && !has(classpath, "junit-jupiter-engine-")) {
            wanted.add(new Artifact("org.junit.jupiter", "junit-jupiter-engine", version(jupiter, JUPITER)));
        }
        var found = new ArrayList<Path>();
        var absent = new ArrayList<MavenLibrary>();
        for (var each : wanted) {
            var jar = beside(platform, each);
            if (jar != null) {
                found.add(jar);
            } else {
                absent.add(new MavenLibrary(each.group() + ":" + each.name() + ":" + each.version(), false));
            }
        }
        if (!absent.isEmpty()) {
            var names = String.join(", ", absent.stream().map(MavenLibrary::coordinates).toList());
            progress.accept("Getting " + names + ", which run the tests, with Maven");
            try {
                maven.resolve(absent, progress).libraries().forEach(library -> found.add(library.jar()));
            } catch (IOException e) {
                throw new IOException(
                    "The tests need " + names + ", which could not be got: " + e.getMessage() +
                        "\nAdd it to the build's test dependencies, or run the build's own tests once",
                    e
                );
            }
        }
        return found;
    }

    private static Path find(List<Path> classpath, Pattern name) {
        return classpath.stream()
            .filter(entry -> name.matcher(String.valueOf(entry.getFileName())).matches())
            .findFirst()
            .orElse(null);
    }

    private static String version(Path jar, Pattern name) {
        var matcher = name.matcher(jar.getFileName().toString());
        return matcher.matches() ? matcher.group(1) : "";
    }

    private static boolean has(List<Path> classpath, String prefix) {
        return classpath.stream().anyMatch(entry -> String.valueOf(entry.getFileName()).startsWith(prefix));
    }

    /**
     * An artifact's jar in the cache {@code jar} is in, laid out as Maven's repository and Coursier's cache are
     * ({@code group/name/version/jar}, the group's parts folders) or as Gradle's is
     * ({@code group/name/version/checksum/jar}); null when it is not there.
     */
    static Path beside(Path jar, Artifact wanted) {
        var maven = up(jar, 6);
        if (maven != null) {
            var found = maven.resolve(wanted.group().replace('.', '/'))
                .resolve(wanted.name())
                .resolve(wanted.version())
                .resolve(wanted.jar());
            if (Files.isRegularFile(found)) {
                return found;
            }
        }
        var gradle = up(jar, 5);
        var versions = (gradle == null) ? null : gradle.resolve(wanted.group()).resolve(wanted.name()).resolve(wanted.version());
        if ((versions == null) || !Files.isDirectory(versions)) {
            return null;
        }
        try (var checksums = Files.list(versions)) {
            return checksums.map(folder -> folder.resolve(wanted.jar()))
                .filter(Files::isRegularFile)
                .findFirst()
                .orElse(null);
        } catch (IOException _) {
            return null;
        }
    }

    private static Path up(Path path, int levels) {
        var at = path.toAbsolutePath();
        for (var i = 0; (i < levels) && (at != null); i++) {
            at = at.getParent();
        }
        return at;
    }
}
