package decaf4j.buildtools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The build tools whose projects decaf4j imports, and the files that tell them apart.
 */
public enum BuildTool {
    MAVEN("Maven", List.of("pom.xml")),
    GRADLE("Gradle", List.of("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts")),
    SBT("sbt", List.of("build.sbt"));

    private final String label;
    private final List<String> markers;

    BuildTool(String label, List<String> markers) {
        this.label = label;
        this.markers = markers;
    }

    public String label() {
        return label;
    }

    /**
     * The build file that marks a folder as this tool's project, such as {@code pom.xml}.
     */
    public String marker() {
        return markers.getFirst();
    }

    /**
     * The tool whose build is in this folder, or null when there is none. A folder with a Gradle or sbt build and a
     * pom.xml is taken as the former: a pom.xml next to them is usually left over or generated.
     */
    public static BuildTool of(Path folder) {
        if (has(folder, GRADLE)) {
            return GRADLE;
        }
        if (has(folder, SBT)) {
            return SBT;
        }
        if (has(folder, MAVEN)) {
            return MAVEN;
        }
        return null;
    }

    /**
     * Tells whether a file marks its folder as a Maven, Gradle or sbt project: pom.xml, build.gradle(.kts),
     * settings.gradle(.kts) or build.sbt.
     */
    public static boolean isProjectFile(Path file) {
        var name = file.getFileName().toString();
        return MAVEN.markers.contains(name) || GRADLE.markers.contains(name) || SBT.markers.contains(name);
    }

    /**
     * Tells whether a file is part of a Maven, Gradle or sbt build, so that saving it means the libraries may change: for
     * sbt, its {@code .sbt} files and what its {@code project} folder builds the build from ({@code .scala} files,
     * {@code build.properties}).
     */
    public static boolean isBuildFile(Path file) {
        var name = file.getFileName().toString();
        var parent = file.getParent();
        var inProjectFolder = (parent != null) && (parent.getFileName() != null) && parent.getFileName().toString().equals("project");
        if (name.endsWith(".sbt") || (inProjectFolder && (name.endsWith(".scala") || name.equals("build.properties")))) {
            return true;
        }
        return name.equals("pom.xml") ||
            name.endsWith(".gradle") ||
            name.endsWith(".gradle.kts") ||
            name.equals("gradle.properties") ||
            name.endsWith(".versions.toml") ||
            name.equals("gradle-wrapper.properties");
    }

    private static boolean has(Path folder, BuildTool tool) {
        return tool.markers.stream().anyMatch(marker -> Files.isRegularFile(folder.resolve(marker)));
    }
}
