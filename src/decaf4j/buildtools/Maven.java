package decaf4j.buildtools;

import decaf4j.process.Processes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Imports a Maven build with one run of {@code mvn} on the JDK decaf4j runs on: the pinned maven-dependency-plugin
 * downloads every module's dependencies and their sources jars into the local repository and lists their files.
 * Pinning the plugin keeps the listing's format the same whichever Maven runs it (3.2.5 or newer).
 *
 * <p>Maven 3 only finds a sibling module's classes once the build has reached the {@code compile} phase, so a build
 * with modules also runs that phase, with compiling, resources and tests skipped.
 *
 * <p>To run a module's code, Maven compiles it and the modules it uses, and the same plugin writes its classpath.
 */
public value class Maven implements BuildImporter {

    static final String PLUGIN = "org.apache.maven.plugins:maven-dependency-plugin:3.6.1";
    static final String CLASSPATH_FILE = "decaf4j-classpath.txt";

    private final Map<String, String> environment;

    Maven(Map<String, String> environment) {
        this.environment = Map.copyOf(environment);
    }

    @Override
    public Imported importProject(Path root, Consumer<String> progress) throws IOException {
        var output = Files.createTempFile("decaf4j-maven", ".txt");
        try {
            var command = command(root, output);
            var env = new HashMap<>(environment);
            env.putIfAbsent("JAVA_HOME", System.getProperty("java.home"));
            var lines = new ArrayList<String>();
            var result = Processes.run("mvn", command, root, null, TIMEOUT, env, line -> {
                lines.add(line);
                var shown = shown(line);
                if (shown != null) {
                    progress.accept(shown);
                }
            });
            var libraries = MavenOutput.libraries(Files.readString(output));
            var problems = lines.stream().filter(line -> line.startsWith("[ERROR]")).map(line -> line.substring(7).strip()).toList();
            if (!result.ok() && libraries.isEmpty()) {
                var why = problems.isEmpty() ? BuildImporter.failure(List.of(result.errors().split("\n")), 15) : problems.getFirst();
                throw new IOException("Maven failed: " + why);
            }
            return new Imported(BuildTool.MAVEN, libraries, result.ok() ? List.of() : problems);
        } finally {
            Files.deleteIfExists(output);
        }
    }

    /**
     * Runs Maven up to {@code compile} (or {@code test-compile}) for the module and the modules it uses, then has the
     * pinned plugin write each module's classpath to {@code target/decaf4j-classpath.txt}. Maven runs on the JDK the
     * program will run on, when one is chosen, so the classes are compiled for it.
     */
    @Override
    public RunClasspath classpath(Path root, Path module, boolean tests, Path javaHome, Consumer<String> progress) throws IOException {
        var target = module.resolve("target");
        var listing = target.resolve(CLASSPATH_FILE);
        Files.deleteIfExists(listing);
        var env = new HashMap<>(environment);
        if (javaHome != null) {
            env.put("JAVA_HOME", javaHome.toString());
        } else {
            env.putIfAbsent("JAVA_HOME", System.getProperty("java.home"));
        }
        var result = Processes.run("mvn", classpathCommand(root, module, tests), root, null, TIMEOUT, env, progress);
        if (!result.ok()) {
            // Maven's errors went to progress with the rest of its log; stderr only has what Maven could not log.
            var errors = BuildImporter.failure(List.of(result.errors().split("\n")), 40);
            throw new IOException("Maven failed with exit code " + result.exitCode() + (errors.isEmpty() ? "" : ":\n" + errors));
        }
        var entries = new ArrayList<Path>();
        if (tests) {
            entries.add(target.resolve("test-classes"));
        }
        entries.add(target.resolve("classes"));
        // The plugin may write nothing for a module without dependencies.
        if (Files.isRegularFile(listing)) {
            entries.addAll(BuildImporter.classpathEntries(Files.readString(listing)));
        }
        return new RunClasspath(entries, Jdk.at(Path.of(env.get("JAVA_HOME"))));
    }

    List<String> classpathCommand(Path root, Path module, boolean tests) {
        var command = new ArrayList<String>();
        command.add(BuildImporter.executable(root, "mvnw", "DECAF4J_MVN", "mvn", environment));
        command.addAll(List.of("--batch-mode", "-T", "1"));
        if (!module.equals(root)) {
            var relative = root.relativize(module).toString().replace('\\', '/');
            command.addAll(List.of("--projects", relative, "--also-make"));
        }
        // A relative output file is taken from each module's own folder, so every module writes its own.
        var goals = List.of(
            tests ? "test-compile" : "compile",
            PLUGIN + ":build-classpath",
            "-Dmdep.outputFile=target/" + CLASSPATH_FILE,
            "-Dmdep.includeScope=" + (tests ? "test" : "runtime")
        );
        command.addAll(goals);
        return command;
    }

    List<String> command(Path root, Path output) throws IOException {
        var command = new ArrayList<String>();
        command.add(BuildImporter.executable(root, "mvnw", "DECAF4J_MVN", "mvn", environment));
        command.addAll(List.of("--batch-mode", "--fail-at-end", "-T", "1"));
        if (hasModules(root)) {
            command.addAll(List.of("-Dmaven.main.skip=true", "-Dmaven.test.skip=true", "-Dmaven.resources.skip=true", "compile"));
        }
        var goals = List.of(
            PLUGIN + ":sources",
            PLUGIN + ":list",
            "-DoutputAbsoluteArtifactFilename=true",
            "-DoutputFile=" + output,
            "-DappendOutput=true",
            "-DfailOnMissingClassifierArtifact=false"
        );
        command.addAll(goals);
        return command;
    }

    private static boolean hasModules(Path root) throws IOException {
        return Files.readString(root.resolve("pom.xml")).contains("<modules>");
    }

    /**
     * What of a line of Maven's log is worth showing as progress: downloads and modules, without the log level.
     */
    private static String shown(String line) {
        var text = line.startsWith("[INFO] ") ? line.substring(7) : line;
        if (text.startsWith("Download") || text.startsWith("Building ") || text.startsWith("[ERROR]")) {
            return text;
        }
        return null;
    }
}
