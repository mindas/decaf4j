package decaf4j.run;

import decaf4j.buildtools.Jdk;
import decaf4j.models.ProjectSettings.LanguageLevel;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The command that runs a configuration's program, the folder it runs in, and the environment variables it adds.
 */
public value record Launch(List<String> command, Path directory, Map<String, String> environment) {

    /**
     * How a file the source launcher would run is debugged instead: compiled by {@code javac -g} first, so the debugger
     * sees its local variables (the source launcher compiles without them), then run from the classes.
     */
    public value record CompiledSourceFile(Launch compile, Launch run) {
    }

    private static final List<String> CLASSPATH_OPTIONS = List.of("-cp", "-classpath", "--class-path");

    /**
     * The class that runs tests, in the JVM of the tests.
     */
    private static final String TEST_RUNNER = "decaf4j.testrunner.Main";

    private static final List<String> ASSERTION_OPTIONS = List.of("-ea", "-enableassertions", "-da", "-disableassertions");

    public Launch {
        command = List.copyOf(command);
        environment = Map.copyOf(environment);
    }

    /**
     * Runs a file with the JDK's source launcher: {@code java [VM options] File.java [arguments]}. With
     * {@code --enable-preview}, the source launcher also needs {@code --source}, which is added for the JDK's own
     * release when the options don't name one.
     */
    public static Launch sourceFile(RunConfiguration configuration, Path root, Jdk jdk) {
        var file = JavaFiles.resolve(root, configuration.file());
        var command = new ArrayList<String>();
        command.add(java(jdk));
        var options = Arguments.split(configuration.vmOptions());
        command.addAll(options);
        if (options.contains("--enable-preview") && options.stream().noneMatch(option -> option.startsWith("--source"))) {
            command.addAll(List.of("--source", Integer.toString(jdk.feature())));
        }
        command.add(file.toString());
        command.addAll(Arguments.split(configuration.programArguments()));
        return new Launch(command, directory(configuration, root, root), Arguments.environment(configuration.environment()));
    }

    /**
     * Runs a main class on a classpath the build gave: {@code java [VM options] -cp classpath Main [arguments]}, in the
     * module's folder unless the configuration names another.
     */
    public static Launch mainClass(RunConfiguration configuration,
                                   Path root,
                                   Path module,
                                   Jdk jdk,
                                   List<Path> classpath,
                                   String mainClass) {
        var command = new ArrayList<String>();
        command.add(java(jdk));
        command.addAll(Arguments.split(configuration.vmOptions()));
        var entries = classpath.stream().map(Path::toString).toList();
        command.addAll(List.of("-cp", String.join(File.pathSeparator, entries), mainClass));
        command.addAll(Arguments.split(configuration.programArguments()));
        return new Launch(command, directory(configuration, root, module), Arguments.environment(configuration.environment()));
    }

    /**
     * Compiles a file the way the source launcher would, but with all debugging information, into {@code classes},
     * and runs its class from there: {@code javac -g -d classes [--release N --enable-preview] [-cp …] --source-path
     * root File.java}, then {@code java [VM options] -cp classes[:…] Main [arguments]}. The source path is the folder
     * the file's package starts in, so other files it uses compile too, as with the source launcher. A
     * {@code --source N} among the VM options, which only the source launcher takes, becomes javac's
     * {@code --release N}.
     */
    public static CompiledSourceFile compiledSourceFile(RunConfiguration configuration, Path root, Jdk jdk, Path classes)
        throws IOException {
        var file = JavaFiles.resolve(root, configuration.file());
        var packageName = JavaFiles.packageName(file);
        var sourceRoot = file.getParent();
        if (!packageName.isEmpty()) {
            var packagePath = Path.of(packageName.replace('.', '/'));
            if (sourceRoot.endsWith(packagePath)) {
                for (var i = 0; i < packagePath.getNameCount(); i++) {
                    sourceRoot = sourceRoot.getParent();
                }
            }
        }
        var options = new ArrayList<String>();
        var classpath = new ArrayList<String>();
        String release = null;
        var given = Arguments.split(configuration.vmOptions());
        for (var i = 0; i < given.size(); i++) {
            var option = given.get(i);
            var hasValue = i + 1 < given.size();
            if (CLASSPATH_OPTIONS.contains(option) && hasValue) {
                classpath.add(given.get(++i));
            } else if (option.equals("--source") && hasValue) {
                release = given.get(++i);
            } else if (option.startsWith("--source=")) {
                release = option.substring("--source=".length());
            } else {
                options.add(option);
            }
        }
        var preview = options.contains("--enable-preview");
        var compile = new ArrayList<String>();
        compile.add(tool(jdk, "javac"));
        compile.addAll(List.of("-g", "-implicit:class", "-d", classes.toString()));
        if (preview) {
            compile.addAll(List.of("--release", (release == null) ? Integer.toString(jdk.feature()) : release, "--enable-preview"));
        } else if (release != null) {
            compile.addAll(List.of("--release", release));
        }
        if (!classpath.isEmpty()) {
            compile.addAll(List.of("-cp", String.join(File.pathSeparator, classpath)));
        }
        compile.addAll(List.of("--source-path", sourceRoot.toString(), file.toString()));
        var command = new ArrayList<String>();
        command.add(java(jdk));
        command.addAll(options);
        var runClasspath = new ArrayList<String>();
        runClasspath.add(classes.toString());
        runClasspath.addAll(classpath);
        command.addAll(List.of("-cp", String.join(File.pathSeparator, runClasspath), JavaFiles.mainClass(file)));
        command.addAll(Arguments.split(configuration.programArguments()));
        var environment = Arguments.environment(configuration.environment());
        var directory = directory(configuration, root, root);
        return new CompiledSourceFile(new Launch(compile, directory, environment), new Launch(command, directory, environment));
    }

    /**
     * Compiles files with all debugging information, and the files on {@code sourcePath} they use, into {@code classes},
     * for the language level given.
     */
    public static Launch compile(Path directory,
                                 Jdk jdk,
                                 LanguageLevel level,
                                 List<Path> files,
                                 List<Path> sourcePath,
                                 List<Path> classpath,
                                 Path classes) {
        var command = new ArrayList<String>();
        command.add(tool(jdk, "javac"));
        command.addAll(List.of("-g", "-parameters", "-implicit:class", "-d", classes.toString()));
        if (!level.isJdkDefault()) {
            command.addAll(List.of("--release", Integer.toString(level.release())));
            if (level.preview()) {
                command.add("--enable-preview");
            }
        }
        if (!classpath.isEmpty()) {
            command.addAll(List.of("-cp", joined(classpath)));
        }
        command.addAll(List.of("--source-path", joined(sourcePath)));
        files.forEach(file -> command.add(file.toString()));
        return new Launch(command, directory, Map.of());
    }

    /**
     * Compiles changed files for a program that runs, into {@code classes}, as the classes it has loaded were:
     * {@code release} is theirs, 0 when not known and negative with preview features. Only the files' own classes are
     * written; what else they use comes from the classpath, or from {@code sourcePath} where that is newer.
     */
    public static Launch recompile(Path directory,
                                   Jdk jdk,
                                   int release,
                                   List<Path> files,
                                   List<Path> sourcePath,
                                   List<Path> classpath,
                                   Path classes) {
        var command = new ArrayList<String>();
        command.add(tool(jdk, "javac"));
        command.addAll(List.of("-g", "-parameters", "-implicit:none", "-Xprefer:newer", "-nowarn", "-d", classes.toString()));
        if (jdk.feature() >= 21) {
            // Annotation processors on the classpath run, as they did in the build.
            command.add("-proc:full");
        }
        if ((release != 0) && ((release < 0) || (release != jdk.feature()))) {
            command.addAll(List.of("--release", Integer.toString(Math.abs(release))));
            if (release < 0) {
                command.add("--enable-preview");
            }
        }
        if (!classpath.isEmpty()) {
            command.addAll(List.of("-cp", joined(classpath)));
        }
        if (!sourcePath.isEmpty()) {
            command.addAll(List.of("--source-path", joined(sourcePath)));
        }
        files.forEach(file -> command.add(file.toString()));
        return new Launch(command, directory, Map.of());
    }

    /**
     * The classpath the command runs its program on, empty when it names none.
     */
    public List<Path> classpath() {
        for (var i = 0; i + 1 < command.size(); i++) {
            if (CLASSPATH_OPTIONS.contains(command.get(i))) {
                return Arrays.stream(command.get(i + 1).split(Pattern.quote(File.pathSeparator)))
                    .filter(entry -> !entry.isEmpty())
                    .map(Path::of)
                    .toList();
            }
        }
        return List.of();
    }

    /**
     * Runs tests with decaf4j's test runner on a classpath: {@code java -ea [VM options] -cp runner:classpath Main port
     * token selection}. As in IntelliJ IDEA, assertions are on, and it runs in the module's folder, unless the
     * configuration says otherwise.
     */
    public static Launch tests(RunConfiguration configuration,
                               Path root,
                               Path module,
                               Jdk jdk,
                               List<Path> classpath,
                               List<String> runnerArguments) throws IOException {
        var command = new ArrayList<String>();
        command.add(java(jdk));
        var options = Arguments.split(configuration.vmOptions());
        if (options.stream().noneMatch(ASSERTION_OPTIONS::contains)) {
            command.add("-ea");
        }
        command.addAll(options);
        var entries = new ArrayList<Path>();
        entries.add(testRunner());
        entries.addAll(classpath);
        command.addAll(List.of("-cp", joined(entries), TEST_RUNNER));
        command.addAll(runnerArguments);
        return new Launch(command, directory(configuration, root, module), Arguments.environment(configuration.environment()));
    }

    /**
     * The folder {@code build.sh} compiles the test runner into, beside decaf4j's own classes.
     */
    private static Path testRunner() throws IOException {
        var name = "/testrunner/" + TEST_RUNNER.replace('.', '/') + ".class";
        var found = Launch.class.getResource(name);
        if (found == null) {
            throw new IOException("decaf4j's test runner is missing: build decaf4j again");
        }
        try {
            var file = Path.of(found.toURI());
            for (var i = 0; i < TEST_RUNNER.split("\\.").length; i++) {
                file = file.getParent();
            }
            return file;
        } catch (URISyntaxException e) {
            throw new IOException("decaf4j's test runner cannot be found: " + e.getMessage(), e);
        }
    }

    private static String joined(List<Path> paths) {
        return String.join(File.pathSeparator, paths.stream().map(Path::toString).toList());
    }

    /**
     * The same command with the JVM made to connect to a debugger listening at {@code address} ({@code host:port})
     * before it runs anything.
     */
    public Launch withDebugger(String address) {
        var changed = new ArrayList<String>(command);
        changed.add(1, "-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,address=" + address);
        return new Launch(changed, directory, environment);
    }

    /**
     * The JDK a configuration runs on: the one it names, else {@code JAVA_HOME} when that is a JDK, else the one decaf4j
     * runs on. Throws when the configuration names a folder that is not a JDK.
     */
    public static Jdk jdk(RunConfiguration configuration, Map<String, String> environment) throws IOException {
        return jdk(configuration, null, environment);
    }

    /**
     * The JDK a configuration runs on: the one it names, else the project's runtime JDK when it has one, else
     * {@code JAVA_HOME} when that is a JDK, else the one decaf4j runs on. Throws when the configuration names a folder
     * that is not a JDK.
     */
    public static Jdk jdk(RunConfiguration configuration, Jdk project, Map<String, String> environment) throws IOException {
        if (!configuration.jdkHome().isEmpty()) {
            var named = Jdk.at(Path.of(configuration.jdkHome()));
            if (named == null) {
                throw new IOException("Not a JDK: " + configuration.jdkHome());
            }
            return named;
        }
        if (project != null) {
            return project;
        }
        var javaHome = environment.getOrDefault("JAVA_HOME", System.getenv("JAVA_HOME"));
        if ((javaHome != null) && !javaHome.isBlank()) {
            var fromEnvironment = Jdk.at(Path.of(javaHome));
            if (fromEnvironment != null) {
                return fromEnvironment;
            }
        }
        var own = Jdk.at(Path.of(System.getProperty("java.home")));
        if (own == null) {
            throw new IOException("No JDK found: set JAVA_HOME, or choose a JDK in the run configuration");
        }
        return own;
    }

    /**
     * A configuration that runs a file as it is, with the project's language level and libraries added to its VM
     * options: {@code --source N}, and {@code --enable-preview} for a level with preview features, unless the options
     * name a release already; and the libraries' jars after the classpath the options give, or as {@code -cp} when they
     * give none. Throws, saying what to change, when {@code jdk} cannot compile for the level.
     */
    public static RunConfiguration withProject(RunConfiguration configuration, LanguageLevel level, Jdk jdk, List<Path> libraries)
        throws IOException {
        var options = new ArrayList<String>(Arguments.split(configuration.vmOptions()));
        var added = new ArrayList<String>();
        var namesRelease = options.stream().anyMatch(option -> option.equals("--source") || option.startsWith("--source="));
        if (!level.isJdkDefault() && !namesRelease) {
            if (level.release() > jdk.feature()) {
                throw new IOException(
                    "The project's language level, " + level.label() + ", is newer than Java " + jdk.feature() +
                        ", which runs the file: choose a JDK or a language level in File › Project Settings"
                );
            }
            if (level.preview() && (level.release() != jdk.feature())) {
                throw new IOException(
                    "Preview features of Java " + level.release() + " need Java " + level.release() + " to run, not Java " +
                        jdk.feature() + ": choose a JDK or a language level in File › Project Settings"
                );
            }
            added.addAll(List.of("--source", Integer.toString(level.release())));
            if (level.preview() && !options.contains("--enable-preview")) {
                added.add("--enable-preview");
            }
        }
        if (!libraries.isEmpty()) {
            var jars = String.join(File.pathSeparator, libraries.stream().map(Path::toString).toList());
            var given = -1;
            for (var i = 0; i + 1 < options.size(); i++) {
                if (CLASSPATH_OPTIONS.contains(options.get(i))) {
                    given = i + 1;
                }
            }
            if (given < 0) {
                added.addAll(List.of("-cp", jars));
            } else {
                options.set(given, options.get(given) + File.pathSeparator + jars);
            }
        }
        if (added.isEmpty() && libraries.isEmpty()) {
            return configuration;
        }
        added.addAll(options);
        return configuration.withVmOptions(Arguments.join(added));
    }

    /**
     * The command as one line, quoted so it can be read back, for the console.
     */
    public String commandLine() {
        return Arguments.join(command);
    }

    private static Path directory(RunConfiguration configuration, Path root, Path fallback) {
        return configuration.workingDirectory().isEmpty() ? fallback : JavaFiles.resolve(root, configuration.workingDirectory());
    }

    private static String java(Jdk jdk) {
        return tool(jdk, "java");
    }

    private static String tool(Jdk jdk, String name) {
        var windows = System.getProperty("os.name").startsWith("Windows");
        return jdk.home().resolve("bin").resolve(windows ? name + ".exe" : name).toString();
    }
}
