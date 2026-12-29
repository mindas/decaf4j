package decaf4j.buildtools;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Imports a build: runs the build tool so that it downloads the libraries into its own cache (Maven's
 * {@code ~/.m2/repository}, Gradle's {@code ~/.gradle/caches}, sbt's Coursier cache) with their sources, and reports
 * where they are.
 * Running a build runs code from the project, so it is only done when the user has agreed to it, or asked to run the
 * project's code.
 */
public sealed interface BuildImporter permits Maven, Gradle, Sbt {

    /**
     * How long an import may take: the first one of a big project downloads a lot.
     */
    Duration TIMEOUT = Duration.ofMinutes(30);

    /**
     * The importer for a tool, using the tool found the usual way: the project's wrapper script, then the
     * {@code DECAF4J_MVN}, {@code DECAF4J_GRADLE} or {@code DECAF4J_SBT} environment variable, then the PATH. {@code environment} adds to
     * the environment the tool runs with.
     */
    static BuildImporter of(BuildTool tool, Map<String, String> environment) {
        return switch (tool) {
            case MAVEN -> new Maven(environment);
            case GRADLE -> new Gradle(environment);
            case SBT -> new Sbt(environment);
        };
    }

    /**
     * Imports the build whose root folder is {@code root}; {@code progress} gets the tool's output line by line.
     * Throws when the tool cannot run or finds nothing at all; problems that leave some libraries out are reported in
     * the result.
     */
    Imported importProject(Path root, Consumer<String> progress) throws IOException;

    /**
     * Compiles a module of the build whose root folder is {@code root} and returns the classpath to run its classes
     * with: its compiled classes, then the libraries and sibling modules it uses at run time, and the JDK the tool ran
     * on. {@code module} is the root or a folder below it with a build file of its own; with {@code tests}, the module's
     * test classes and test libraries are on the classpath too. {@code javaHome}, when not null, is the JDK the program
     * will run on, for the tool to run on when it can. {@code progress} gets the tool's output line by line. Throws when
     * the tool fails, as when the code does not compile.
     */
    RunClasspath classpath(Path root, Path module, boolean tests, Path javaHome, Consumer<String> progress) throws IOException;

    /**
     * Compiles a module's tests and returns the classpath to run them with, as {@link #classpath} does. {@code sourceSet}
     * is the source set they are in; only Gradle has any but {@code test}.
     */
    default RunClasspath testClasspath(Path root, Path module, String sourceSet, Path javaHome, Consumer<String> progress)
        throws IOException {
        return classpath(root, module, true, javaHome, progress);
    }

    /**
     * The command that starts the tool for a project: its wrapper when it has one, else {@code variable} from the
     * environment, else {@code command} from the PATH.
     */
    static String executable(Path root, String wrapper, String variable, String command, Map<String, String> environment) {
        var windows = Jdk.isWindows();
        var wrapperExtension = wrapper.equals("gradlew") ? ".bat" : ".cmd";
        var script = root.resolve(windows ? wrapper + wrapperExtension : wrapper);
        if (Files.isRegularFile(script) && (windows || Files.isExecutable(script))) {
            return script.toString();
        }
        var named = environment.getOrDefault(variable, System.getenv(variable));
        if ((named != null) && !named.isBlank()) {
            return named;
        }
        var extension = command.equals("mvn") ? ".cmd" : ".bat";
        return windows ? command + extension : command;
    }

    /**
     * The last lines of a failed tool's output that explain the failure, for an error message.
     */
    static String failure(List<String> lines, int count) {
        var kept = lines.stream().filter(line -> !line.isBlank()).toList();
        return String.join("\n", kept.subList(Math.max(0, kept.size() - count), kept.size()));
    }

    /**
     * The entries of a classpath file that lists them one per line, or with the platform's path separator.
     */
    static List<Path> classpathEntries(String text) {
        var entries = new ArrayList<Path>();
        for (var line : text.split("\\R")) {
            for (var entry : line.split(Pattern.quote(File.pathSeparator))) {
                if (!entry.isBlank()) {
                    entries.add(Path.of(entry.strip()));
                }
            }
        }
        return entries;
    }
}
