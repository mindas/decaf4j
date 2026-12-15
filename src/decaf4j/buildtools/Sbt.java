package decaf4j.buildtools;

import decaf4j.process.ProcessResult;
import decaf4j.process.Processes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Imports an sbt build by running sbt with a command of decaf4j's, which goes through every project of the build,
 * resolves its compile, runtime and test classpaths and their sources, and writes them to a file, as decaf4j's Gradle
 * init script does. sbt downloads into its own cache (Coursier's, or Ivy's for an old build). The command is Scala that
 * decaf4j hands to sbt's {@code set}, from {@code resources/decaf4j/buildtools}; it uses only APIs sbt 1 has had since
 * 1.1. Importing compiles nothing: a project's libraries are its {@code managedClasspath} (what sbt resolved) and its
 * {@code unmanagedClasspath} (the jars in {@code lib/}), not its {@code dependencyClasspath}, which holds the classes of
 * the projects it depends on, so that asking for it compiles them, and fails the import when they do not compile. To
 * run a project's code, another command compiles it and writes its classpath.
 *
 * <p>sbt runs on the JDK in {@code JAVA_HOME} when one is set, as it does from a terminal, since a build often needs
 * an older JDK than decaf4j's; else on the JDK decaf4j runs on.
 */
public value class Sbt implements BuildImporter {

    private static final String LIBRARIES_COMMAND = "/decaf4j/buildtools/sbt-libraries.scala";
    private static final String CLASSPATH_COMMAND = "/decaf4j/buildtools/sbt-classpath.scala";

    private final Map<String, String> environment;

    Sbt(Map<String, String> environment) {
        this.environment = Map.copyOf(environment);
    }

    @Override
    public Imported importProject(Path root, Consumer<String> progress) throws IOException {
        var output = Files.createTempFile("decaf4j-sbt", ".tsv");
        try {
            var lines = new ArrayList<String>();
            var command = command(root, List.of("-Ddecaf4j.output=" + output), "set " + resource(LIBRARIES_COMMAND), "decaf4jLibraries");
            var result = Processes.run("sbt", command, root, null, TIMEOUT, env(null), line -> {
                lines.add(line);
                var shown = shown(line);
                if (shown != null) {
                    progress.accept(shown);
                }
            });
            var problems = new ArrayList<String>();
            var libraries = SbtOutput.libraries(Files.readString(output, StandardCharsets.UTF_8), problems);
            if (!result.ok() && libraries.isEmpty()) {
                throw new IOException("sbt failed:\n" + failure(lines, result, 15));
            }
            return new Imported(BuildTool.SBT, libraries, problems);
        } finally {
            Files.deleteIfExists(output);
        }
    }

    /**
     * Has decaf4j's classpath command compile the project of the build whose folder holds {@code module} (the deepest,
     * as projects may sit inside one another) and write its runtime classpath, or its test classpath with
     * {@code tests}. sbt runs on the program's JDK when one is chosen.
     */
    @Override
    public RunClasspath classpath(Path root, Path module, boolean tests, Path javaHome, Consumer<String> progress) throws IOException {
        var output = Files.createTempFile("decaf4j-classpath", ".txt");
        try {
            var lines = new ArrayList<String>();
            var properties = List.of("-Ddecaf4j.output=" + output, "-Ddecaf4j.module=" + module, "-Ddecaf4j.tests=" + tests);
            var command = command(root, properties, "set " + resource(CLASSPATH_COMMAND), "decaf4jClasspath");
            var env = env(javaHome);
            var result = Processes.run("sbt", command, root, null, TIMEOUT, env, line -> {
                lines.add(line);
                progress.accept(line);
            });
            var text = Files.readString(output, StandardCharsets.UTF_8);
            if (text.startsWith("!")) {
                throw new IOException(text.substring(1).strip());
            }
            if (!result.ok()) {
                throw new IOException("sbt failed with exit code " + result.exitCode() + ":\n" + failure(lines, result, 40));
            }
            var home = env.getOrDefault("JAVA_HOME", System.getenv("JAVA_HOME"));
            return new RunClasspath(BuildImporter.classpathEntries(text), (home == null) ? null : Jdk.at(Path.of(home)));
        } finally {
            Files.deleteIfExists(output);
        }
    }

    /**
     * The command that runs sbt in batch mode, without colours or the progress display, with system properties for
     * decaf4j's command and then sbt commands, each one argument.
     */
    List<String> command(Path root, List<String> properties, String... commands) {
        var command = new ArrayList<String>();
        command.add(BuildImporter.executable(root, "sbt", "DECAF4J_SBT", "sbt", environment));
        command.addAll(List.of("-batch", "-no-colors", "-Dsbt.supershell=false"));
        command.addAll(properties);
        command.addAll(List.of(commands));
        return command;
    }

    /**
     * The environment sbt runs with: on {@code javaHome} when it is not null, else on {@code JAVA_HOME} when the
     * environment has one, else on decaf4j's JDK.
     */
    private Map<String, String> env(Path javaHome) {
        var env = new HashMap<String, String>(environment);
        if (javaHome != null) {
            env.put("JAVA_HOME", javaHome.toString());
        } else if (!env.containsKey("JAVA_HOME") && (System.getenv("JAVA_HOME") == null)) {
            env.put("JAVA_HOME", System.getProperty("java.home"));
        }
        return env;
    }

    /**
     * One of decaf4j's sbt commands, the Scala that {@code set} adds it with.
     */
    private static String resource(String name) throws IOException {
        try (var in = Sbt.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("decaf4j's sbt command " + name + " is missing from the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
    }

    /**
     * What of a line of sbt's log is worth showing as progress: all but blank lines, without the {@code [info]} level.
     */
    private static String shown(String line) {
        var text = line.startsWith("[info] ") ? line.substring(7) : line;
        return text.isBlank() ? null : text;
    }

    /**
     * Why sbt failed: its {@code [error]} lines (it logs to standard output), else what it wrote to standard error.
     */
    private static String failure(List<String> lines, ProcessResult result, int count) {
        var errors = lines.stream().filter(line -> line.startsWith("[error]")).map(line -> line.substring(7).strip()).toList();
        return errors.isEmpty() ? BuildImporter.failure(List.of(result.errors().split("\n")), count) : BuildImporter.failure(errors, count);
    }
}
