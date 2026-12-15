package decaf4j.buildtools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Picks the JDK to run Gradle on. Every Gradle release runs on a range of Java versions: from 8 (17 since Gradle 9)
 * up to the newest Java that existed when it came out, so the JDK decaf4j itself runs on is often too new and
 * {@code JAVA_HOME} may be too old. The choice, in order: the JDK the build names with {@code org.gradle.java.home},
 * left to Gradle; {@code JAVA_HOME} when Gradle supports it; otherwise the newest installed JDK that it supports.
 */
final class GradleJvm {

    /**
     * The first Gradle version that runs on each Java version, from Gradle's compatibility matrix.
     */
    private static final List<Support> SUPPORT = List.of(
        new Support(8, "2.0"),
        new Support(9, "4.3"),
        new Support(10, "4.7"),
        new Support(11, "5.0"),
        new Support(12, "5.4"),
        new Support(13, "6.0"),
        new Support(14, "6.3"),
        new Support(15, "6.7"),
        new Support(16, "7.0"),
        new Support(17, "7.3"),
        new Support(18, "7.5"),
        new Support(19, "7.6"),
        new Support(20, "8.3"),
        new Support(21, "8.5"),
        new Support(22, "8.8"),
        new Support(23, "8.10"),
        new Support(24, "8.14"),
        new Support(25, "9.1")
    );

    private value record Support(int java, String firstGradle) {
    }

    /**
     * The Java versions a Gradle version runs on, both ends included.
     */
    value record Range(int lowest, int highest) {

        boolean contains(int java) {
            return (java >= lowest) && (java <= highest);
        }

        @Override
        public String toString() {
            return (lowest == highest) ? "Java " + lowest : "Java " + lowest + " to " + highest;
        }
    }

    private GradleJvm() {
    }

    static Range range(String gradleVersion) {
        var lowest = (compare(gradleVersion, "9.0") >= 0) ? 17 : 8;
        var highest = 8;
        for (var support : SUPPORT) {
            if (compare(gradleVersion, support.firstGradle()) >= 0) {
                highest = support.java();
            }
        }
        return new Range(lowest, Math.max(lowest, highest));
    }

    /**
     * The JDK to set as {@code JAVA_HOME} for Gradle, or null to leave the environment alone because the build chooses
     * its own with {@code org.gradle.java.home} or the Gradle version is unknown. Throws when no installed JDK fits.
     */
    static Jdk choose(String gradleVersion, Path projectRoot, Map<String, String> environment, List<Jdk> installed) throws IOException {
        var user = Path.of(System.getProperty("user.home"));
        var gradleHome = Path.of(environment.getOrDefault("GRADLE_USER_HOME", user.resolve(".gradle").toString()));
        if (namesJavaHome(projectRoot.resolve("gradle.properties")) || namesJavaHome(gradleHome.resolve("gradle.properties"))) {
            return null;
        }
        if (gradleVersion == null) {
            return null;
        }
        var range = range(gradleVersion);
        var javaHome = environment.get("JAVA_HOME");
        if ((javaHome != null) && !javaHome.isBlank()) {
            var current = Jdk.at(Path.of(javaHome));
            if ((current != null) && range.contains(current.feature())) {
                return current;
            }
        }
        for (var jdk : installed) {
            if (range.contains(jdk.feature())) {
                return jdk;
            }
        }
        var found = installed.stream().map(jdk -> Integer.toString(jdk.feature())).distinct().toList();
        throw new IOException(
            "Gradle " + gradleVersion + " runs on " + range + ", and no such JDK was found (installed: Java " +
                String.join(", ", found) + "). Install one, or name it with org.gradle.java.home in gradle.properties."
        );
    }

    /**
     * Compares version numbers part by part: 8.10 is newer than 8.9, and 9.0-rc-1 counts as 9.0.
     */
    static int compare(String a, String b) {
        var left = numbers(a);
        var right = numbers(b);
        for (var i = 0; i < Math.max(left.length, right.length); i++) {
            var x = (i < left.length) ? left[i] : 0;
            var y = (i < right.length) ? right[i] : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    private static int[] numbers(String version) {
        var head = version.split("[^0-9.]", 2)[0];
        return List.of(head.split("\\.")).stream().filter(part -> !part.isEmpty()).mapToInt(Integer::parseInt).toArray();
    }

    private static boolean namesJavaHome(Path properties) throws IOException {
        if (!Files.isRegularFile(properties)) {
            return false;
        }
        var values = new Properties();
        try (var reader = Files.newBufferedReader(properties)) {
            values.load(reader);
        }
        var home = values.getProperty("org.gradle.java.home");
        return (home != null) && !home.isBlank();
    }
}
