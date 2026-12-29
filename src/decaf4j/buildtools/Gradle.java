package decaf4j.buildtools;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import decaf4j.process.Processes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Imports a Gradle build by running it with decaf4j's init script, which adds a task to every project that resolves
 * its classpaths and their sources and writes them to a file. Gradle downloads into its own cache. Gradle runs on a JDK
 * its version supports (see {@link GradleJvm}), which is often not the JDK decaf4j runs on. To run a project's code,
 * another init script compiles it and reports its classpath.
 */
public value class Gradle implements BuildImporter {

    private static final String INIT_SCRIPT = "/decaf4j/buildtools/libraries.gradle";
    private static final String CLASSPATH_SCRIPT = "/decaf4j/buildtools/classpath.gradle";
    private static final Pattern WRAPPER_VERSION = Pattern.compile("gradle-([0-9][0-9.]*(?:-(?:rc|milestone)-[0-9]+)?)-(?:bin|all)\\.zip");
    private static final Pattern VERSION_LINE = Pattern.compile("(?m)^Gradle ([0-9][^\\s]*)");

    private final Map<String, String> environment;

    Gradle(Map<String, String> environment) {
        this.environment = Map.copyOf(environment);
    }

    /**
     * The Gradle command for a build and the environment to run it with, on a JDK its version supports; {@code jdk} is
     * null when the build names its own in gradle.properties.
     */
    private value record Launcher(String executable, Map<String, String> env, Jdk jdk) {
    }

    @Override
    public Imported importProject(Path root, Consumer<String> progress) throws IOException {
        var launcher = launcher(root, null, progress);
        var script = initScript(INIT_SCRIPT, "decaf4j-libraries");
        var output = Files.createTempDirectory("decaf4j-gradle");
        try {
            var command = List.of(
                launcher.executable(),
                "--console=plain",
                "-Dorg.gradle.configuration-cache=false",
                "--init-script",
                script.toString(),
                "-Ddecaf4j.output=" + output,
                "decaf4jLibraries"
            );
            var result = Processes.run("gradle", command, root, null, TIMEOUT, launcher.env(), line -> {
                if (!line.isBlank()) {
                    progress.accept(line);
                }
            });
            if (!result.ok()) {
                throw new IOException("Gradle failed:\n" + BuildImporter.failure(List.of(result.errors().split("\n")), 12));
            }
            var libraries = new Libraries();
            var problems = new ArrayList<String>();
            try (var reports = Files.list(output)) {
                for (var report : reports.filter(file -> file.toString().endsWith(".tsv")).sorted().toList()) {
                    GradleOutput.read(Files.readString(report), libraries, problems);
                }
            }
            return new Imported(BuildTool.GRADLE, libraries.list(), problems);
        } finally {
            Files.deleteIfExists(script);
            MoreFiles.deleteRecursively(output, RecursiveDeleteOption.ALLOW_INSECURE);
        }
    }

    /**
     * Has decaf4j's classpath init script add a task to the project in {@code module} that compiles its main (or test)
     * source set and writes the source set's runtime classpath. Gradle runs on the program's JDK when its version
     * supports it, else on another one that it does; the build's own toolchain settings, if any, say what the code is
     * compiled for.
     */
    @Override
    public RunClasspath classpath(Path root, Path module, boolean tests, Path javaHome, Consumer<String> progress) throws IOException {
        return sourceSetClasspath(root, module, tests ? "test" : "main", javaHome, progress);
    }

    @Override
    public RunClasspath testClasspath(Path root, Path module, String sourceSet, Path javaHome, Consumer<String> progress)
        throws IOException {
        return sourceSetClasspath(root, module, sourceSet, javaHome, progress);
    }

    private RunClasspath sourceSetClasspath(Path root, Path module, String sourceSet, Path javaHome, Consumer<String> progress)
        throws IOException {
        var launcher = launcher(root, javaHome, progress);
        var script = initScript(CLASSPATH_SCRIPT, "decaf4j-classpath");
        var output = Files.createTempFile("decaf4j-classpath", ".txt");
        try {
            var command = List.of(
                launcher.executable(),
                "--console=plain",
                "-Dorg.gradle.configuration-cache=false",
                "--init-script",
                script.toString(),
                "-Ddecaf4j.project=" + module,
                "-Ddecaf4j.sourceSet=" + sourceSet,
                "-Ddecaf4j.output=" + output,
                "decaf4jClasspath"
            );
            var result = Processes.run("gradle", command, root, null, TIMEOUT, launcher.env(), progress);
            if (!result.ok()) {
                throw new IOException("Gradle failed:\n" + BuildImporter.failure(List.of(result.errors().split("\n")), 40));
            }
            var text = Files.readString(output);
            if (text.startsWith("!")) {
                throw new IOException(text.substring(1).strip());
            }
            return new RunClasspath(BuildImporter.classpathEntries(text), launcher.jdk());
        } finally {
            Files.deleteIfExists(script);
            Files.deleteIfExists(output);
        }
    }

    /**
     * Finds the Gradle to run for a build and a JDK it runs on, preferring {@code javaHome} when it is not null, and
     * says which in {@code progress}.
     */
    private Launcher launcher(Path root, Path javaHome, Consumer<String> progress) throws IOException {
        var executable = BuildImporter.executable(root, "gradlew", "DECAF4J_GRADLE", "gradle", environment);
        var env = new HashMap<String, String>(System.getenv());
        env.putAll(environment);
        if (javaHome != null) {
            env.put("JAVA_HOME", javaHome.toString());
        }
        var version = version(root, executable, env);
        var jdk = GradleJvm.choose(version, root, env, Jdk.installed(env));
        if (jdk != null) {
            env.put("JAVA_HOME", jdk.home().toString());
            progress.accept("Running Gradle " + version + " on Java " + jdk.version());
        }
        return new Launcher(executable, env, jdk);
    }

    /**
     * Copies one of decaf4j's init scripts to a temporary file, for Gradle to read.
     */
    private static Path initScript(String resource, String prefix) throws IOException {
        try (var in = Gradle.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("decaf4j's Gradle init script " + resource + " is missing from the classpath");
            }
            var script = Files.createTempFile(prefix, ".gradle");
            Files.write(script, in.readAllBytes());
            return script;
        }
    }

    /**
     * The Gradle version the build runs on: from the wrapper's properties when there is a wrapper, else what the
     * installed Gradle says; null when neither tells.
     */
    static String version(Path root, String executable, Map<String, String> env) {
        var properties = root.resolve("gradle/wrapper/gradle-wrapper.properties");
        if (Files.isRegularFile(properties)) {
            var values = new Properties();
            try (var reader = Files.newBufferedReader(properties)) {
                values.load(reader);
                var matcher = WRAPPER_VERSION.matcher(values.getProperty("distributionUrl", ""));
                if (matcher.find()) {
                    return matcher.group(1);
                }
            } catch (IOException _) {
                // Fall through to asking Gradle.
            }
        }
        try {
            var result = Processes.run("gradle --version", List.of(executable, "--version"), root, null, Duration.ofMinutes(2), env, null);
            var matcher = VERSION_LINE.matcher(result.out());
            return matcher.find() ? matcher.group(1) : null;
        } catch (IOException _) {
            return null;
        }
    }
}
