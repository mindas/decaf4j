package decaf4j.buildtools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * An installed JDK: its home folder and its Java version, read from the {@code release} file every JDK since 9 (and
 * most builds of 8) has in its home.
 */
public value record Jdk(Path home, int feature, String version) {

    private static final Pattern JAVA_VERSION = Pattern.compile("^JAVA_VERSION=\"?([^\"]+)\"?", Pattern.MULTILINE);

    /**
     * The JDK in {@code home}, or null when it is not a JDK home.
     */
    public static Jdk at(Path home) {
        var release = home.resolve("release");
        var java = home.resolve("bin").resolve(isWindows() ? "java.exe" : "java");
        if (!Files.isRegularFile(release) || !Files.isRegularFile(java)) {
            return null;
        }
        try {
            var matcher = JAVA_VERSION.matcher(Files.readString(release));
            if (!matcher.find()) {
                return null;
            }
            var version = matcher.group(1).strip();
            return new Jdk(home.toAbsolutePath().normalize(), feature(version), version);
        } catch (IOException | NumberFormatException _) {
            return null;
        }
    }

    /**
     * The JDK whose own sources Ctrl+click opens: {@code JAVA_HOME}'s, the JDK a project is usually built with, when it
     * has them, else the one decaf4j runs on; null when neither was installed with its sources. {@code environment}
     * adds to decaf4j's.
     */
    public static Jdk forSources(Map<String, String> environment) {
        var javaHome = environment.getOrDefault("JAVA_HOME", System.getenv("JAVA_HOME"));
        var homes = new ArrayList<Path>();
        if ((javaHome != null) && !javaHome.isBlank()) {
            homes.add(Path.of(javaHome));
        }
        homes.add(Path.of(System.getProperty("java.home")));
        for (var home : homes) {
            var jdk = at(home);
            if ((jdk != null) && (jdk.sources() != null)) {
                return jdk;
            }
        }
        return null;
    }

    /**
     * The JDK a project's settings name, by its home and its version: the JDK in {@code home}, else, as on another
     * machine, the newest of the {@code installed} JDKs with the same feature release. Null when the settings name no
     * JDK. Throws, saying so, when the JDK is not there and none of its release is installed.
     */
    public static Jdk chosen(String home, String version, Supplier<List<Jdk>> installed) throws IOException {
        if ((home == null) || home.isBlank()) {
            return null;
        }
        var there = at(Path.of(home));
        if (there != null) {
            return there;
        }
        var release = 0;
        try {
            release = feature(version);
        } catch (RuntimeException _) {
            // No version to go by.
        }
        for (var jdk : installed.get()) {
            if ((release > 0) && (jdk.feature() == release)) {
                return jdk;
            }
        }
        var name = (release > 0) ? "Java " + release + " (" + home + ")" : home;
        throw new IOException("The project's JDK, " + name + ", is not installed: choose another in File › Project Settings");
    }

    /**
     * The sources of the JDK's own classes, {@code lib/src.zip}, laid out by module ({@code java.base/java/lang/...});
     * null when the JDK was installed without them.
     */
    public Path sources() {
        var zip = home.resolve("lib").resolve("src.zip");
        return Files.isRegularFile(zip) ? zip : null;
    }

    /**
     * The feature release of a Java version string: 8 for {@code 1.8.0_392}, 25 for {@code 25.0.4}, 28 for
     * {@code 28-ea}.
     */
    static int feature(String version) {
        var parts = version.split("[^0-9]+");
        var first = Integer.parseInt(parts[0]);
        return ((first == 1) && (parts.length > 1)) ? Integer.parseInt(parts[1]) : first;
    }

    /**
     * The JDKs that can be found without asking: the one decaf4j runs on, {@code JAVA_HOME}, and those in the folders
     * where SDKMAN!, Gradle's toolchain downloads, IntelliJ IDEA, Linux packages, macOS and Windows installers put them.
     * Each JDK is listed once, newest first.
     */
    public static List<Jdk> installed(Map<String, String> environment) {
        var homes = new ArrayList<Path>();
        homes.add(Path.of(System.getProperty("java.home")));
        var javaHome = environment.get("JAVA_HOME");
        if ((javaHome != null) && !javaHome.isBlank()) {
            homes.add(Path.of(javaHome));
        }
        var user = Path.of(System.getProperty("user.home"));
        var gradleHome = environment.getOrDefault("GRADLE_USER_HOME", user.resolve(".gradle").toString());
        var folders = List.of(
            user.resolve(".sdkman/candidates/java"),
            Path.of(gradleHome, "jdks"),
            user.resolve(".jdks"),
            user.resolve(".asdf/installs/java"),
            Path.of("/usr/lib/jvm"),
            Path.of("/Library/Java/JavaVirtualMachines"),
            user.resolve("Library/Java/JavaVirtualMachines"),
            Path.of("C:\\Program Files\\Java"),
            Path.of("C:\\Program Files\\Eclipse Adoptium")
        );
        for (var folder : folders) {
            homes.addAll(children(folder));
        }
        var found = new LinkedHashMap<Path, Jdk>();
        for (var home : homes) {
            for (var candidate : List.of(home, home.resolve("Contents/Home"))) {
                var jdk = at(candidate);
                if (jdk != null) {
                    found.putIfAbsent(realPath(jdk.home()), jdk);
                }
            }
        }
        return found.values().stream().sorted((a, b) -> Integer.compare(b.feature(), a.feature())).toList();
    }

    private static List<Path> children(Path folder) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (var list = Files.list(folder)) {
            return list.filter(Files::isDirectory).toList();
        } catch (IOException _) {
            return List.of();
        }
    }

    private static Path realPath(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException _) {
            return path;
        }
    }

    static boolean isWindows() {
        return System.getProperty("os.name").startsWith("Windows");
    }
}
