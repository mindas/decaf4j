package decaf4j.controllers;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import decaf4j.buildtools.BuildImporter;
import decaf4j.buildtools.BuildTool;
import decaf4j.buildtools.Jdk;
import decaf4j.buildtools.ProjectLibraries;
import decaf4j.buildtools.RunClasspath;
import decaf4j.debug.Breakpoints;
import decaf4j.debug.DebugSession;
import decaf4j.debug.Frame;
import decaf4j.debug.Pause;
import decaf4j.debug.Reload;
import decaf4j.debug.SourceLine;
import decaf4j.debug.Variable;
import decaf4j.models.ProjectSettings;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import decaf4j.process.Processes;
import decaf4j.process.RunningProcess;
import decaf4j.run.JavaFiles;
import decaf4j.run.Launch;
import decaf4j.run.RunConfiguration;
import decaf4j.run.RunConfigurations;
import decaf4j.testing.TestEvent;
import decaf4j.testing.TestLibraries;
import decaf4j.testing.TestLink;
import decaf4j.testing.TestResults;
import decaf4j.testing.TestSelector;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;

/**
 * The project's run configurations, and the programs run from them. A run of a {@link RunConfiguration.Kind#BUILD}
 * configuration first has Maven or Gradle compile the module and report its classpath, with the tool's output in the
 * run's console. Each run works on a virtual thread of its own, and several can run at once; the window hears about them
 * on the event dispatch thread. The configurations are kept in decaf4j's config folder, not in the project.
 *
 * <p>A run can also be debugged: its program starts with a debug agent that connects to a {@link DebugSession}, which
 * stops it at the project's breakpoints; an {@link RunConfiguration.Kind#ATTACH} configuration attaches the debugger
 * to a JVM already running instead. While a run is debugged, what the window asks of its debugger (variables,
 * expressions, steps) is done in order on a virtual thread of the run's own, and answered on the event dispatch thread.
 * The breakpoints are kept in decaf4j's config folder too.
 */
public final class RunController {

    /**
     * What the controller tells the window. All calls arrive on the event dispatch thread.
     */
    public interface View {

        void configurationsChanged(RunConfigurations configurations);

        /**
         * A run started: it has no output yet.
         */
        void started(Run run);

        void output(Run run, String text, Output kind);

        /**
         * A run ended: its program exited, was stopped, or never started.
         */
        void finished(Run run);

        /**
         * Tests of a run went on: its {@link Run#tests} changed, and {@code printed} was added to what they printed. For a
         * run of tests, this has all its output, which {@link #output} is not called for.
         */
        default void tested(Run run, List<TestResults.Piece> printed) {
        }

        void showMessage(String text);

        /**
         * A debugged program stopped; its stopped thread's stack and threads are in {@code pause}.
         */
        void paused(Run run, Pause pause);

        /**
         * A debugged program that was stopped runs again.
         */
        void resumed(Run run);

        void breakpointsChanged(Breakpoints breakpoints);
    }

    /**
     * Where a piece of a console's text comes from: the program's stdout or stderr, what the user typed, or decaf4j
     * itself (the command, the build's output, how the program ended).
     */
    public enum Output {
        OUT,
        ERROR,
        INPUT,
        SYSTEM
    }

    /**
     * One run of a configuration, from building its classpath to its program's exit. Identity matters, so this is not
     * a value class: the window keeps one console per run, and the same configuration may run twice at once.
     */
    public static final class Run {

        private final int id;
        private final RunConfiguration configuration;
        private final boolean debug;
        private final ExecutorService commands;
        private final Object lock = new Object();
        private final TestResults tests;

        /**
         * What to run of its configuration's tests, as when those that failed are run again; empty for all.
         */
        private final List<TestSelector> only;
        private final ConcurrentLinkedQueue<Item> pending = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean flushScheduled = new AtomicBoolean();
        private Thread worker;
        private RunningProcess process;
        private DebugSession session;
        private Path scratch;
        private boolean stopped;

        /**
         * What its classes were compiled with and run on, for {@link RunController#reload}: when they were last compiled,
         * the classpath, and the JDK; null while that is not known.
         */
        private volatile long compiledAt = System.currentTimeMillis();
        private volatile List<Path> classpath;
        private final AtomicBoolean reloading = new AtomicBoolean();
        private volatile boolean running = true;
        private volatile Integer exitCode;
        private volatile Pause pause;

        private Run(int id, RunConfiguration configuration, boolean debug, List<TestSelector> only, CpuUse.Use running) {
            this.id = id;
            this.only = List.copyOf(only);
            tests = (configuration.kind() == RunConfiguration.Kind.TEST) ? new TestResults(configuration.name()) : null;
            this.configuration = configuration;
            this.debug = debug;
            commands = debug ? Executors.newSingleThreadExecutor(CpuUse.virtualThreads("debug-" + id, running)) : null;
        }

        public int id() {
            return id;
        }

        public RunConfiguration configuration() {
            return configuration;
        }

        public boolean isRunning() {
            return running;
        }

        /**
         * Whether the run is debugged rather than only run.
         */
        public boolean isDebug() {
            return debug;
        }

        /**
         * How the tests go, on the event dispatch thread; null when the run runs none.
         */
        public TestResults tests() {
            return tests;
        }

        /**
         * Whether the run is of all the tests of a file or folder, not of some chosen.
         */
        public boolean isWhole() {
            return only.isEmpty() && configuration.tests().isEmpty();
        }

        /**
         * Where the debugged program stopped, or null while it runs (or when the run is not debugged).
         */
        public Pause pause() {
            return pause;
        }

        /**
         * Whether the debugger is connected to the program.
         */
        public boolean isDebuggerConnected() {
            synchronized (lock) {
                return session != null;
            }
        }

        private DebugSession session() {
            synchronized (lock) {
                return session;
            }
        }

        /**
         * The program's exit code, or null while it runs or when it never started.
         */
        public Integer exitCode() {
            return exitCode;
        }

        /**
         * Whether the program reads what the user types: it started and has not exited.
         */
        public boolean acceptsInput() {
            synchronized (lock) {
                return (process != null) && process.isAlive();
            }
        }
    }

    /**
     * What a run's threads hand to the window, in the order it happened.
     */
    private sealed interface Item {
    }

    private value record Piece(String text, Output kind) implements Item {
    }

    private value record Tested(TestEvent event) implements Item {
    }

    /**
     * How long after the tests' JVM ended the last of what it said may take to arrive.
     */
    private static final int LAST_WORDS_MILLIS = 5000;

    private static final int ATTACH_TIMEOUT_MILLIS = 10_000;

    private static final int FLUSHED_AT_ONCE = 2000;

    private static final Duration COMPILE_TIMEOUT = Duration.ofMinutes(5);

    /**
     * How many of the classes reloaded are named.
     */
    private static final int NAMED_AT_MOST = 5;

    private final View view;
    private final Map<String, String> environment;
    private final AtomicInteger runIds = new AtomicInteger();
    private final Activities activities = new Activities();
    private final List<Run> runs = new ArrayList<>();

    /**
     * Whom runs are for, in the Activity Monitor: the project opened. A run's program counts for it, by the
     * configuration's name.
     */
    private final CpuUse.Owner cpu = new CpuUse.Owner("");
    private final CpuUse.Use running = new CpuUse.Use(Work.RUNS.key(), cpu);
    private RunConfigurations configurations = RunConfigurations.empty();
    private volatile Breakpoints breakpoints = Breakpoints.none();
    private volatile ProjectSettings settings = ProjectSettings.DEFAULT;
    private volatile List<Path> projectLibraries = List.of();
    private volatile Supplier<List<Path>> sourceRoots = List::of;
    private volatile Supplier<List<Path>> libraryClasspath = List::of;
    private Path root;

    public RunController(View view) {
        this(view, Map.of());
    }

    /**
     * A controller running programs and build tools with {@code environment} added to theirs.
     */
    public RunController(View view, Map<String, String> environment) {
        this.view = view;
        this.environment = Map.copyOf(environment);
    }

    /**
     * Reads the configurations kept for a project folder that was just opened. Call on the event dispatch thread.
     */
    public void open(Path folder) {
        root = folder;
        cpu.rename(String.valueOf(folder.getFileName()));
        try {
            configurations = RunConfigurations.load(folder);
        } catch (IOException e) {
            configurations = RunConfigurations.empty();
            view.showMessage("Cannot read the run configurations: " + e.getMessage());
        }
        try {
            breakpoints = Breakpoints.load(folder);
        } catch (IOException e) {
            breakpoints = Breakpoints.none();
            view.showMessage("Cannot read the breakpoints: " + e.getMessage());
        }
        view.configurationsChanged(configurations);
        view.breakpointsChanged(breakpoints);
    }

    /**
     * Takes the open project's settings, and the jars of the libraries the user added to it: programs run on the
     * project's JDK unless their configuration names another, and files run as they are are compiled for its language
     * level, with those jars on their classpath. Programs a Maven or Gradle build runs get the classpath and language
     * level the build gives.
     */
    public void projectChanged(ProjectSettings newSettings, List<Path> libraries) {
        settings = newSettings;
        projectLibraries = List.copyOf(libraries);
    }

    /**
     * Where to ask for the project's source folders, which tests compiled without a build may use classes of. It is asked
     * on a run's thread.
     */
    public void useSourceRoots(Supplier<List<Path>> roots) {
        sourceRoots = roots;
    }

    /**
     * Where to ask for the project's libraries, which classes reloaded into a JVM decaf4j did not start may use. It is asked
     * on a thread of its own.
     */
    public void useClasspath(Supplier<List<Path>> classpath) {
        libraryClasspath = classpath;
    }

    public RunConfigurations configurations() {
        return configurations;
    }

    public Path root() {
        return root;
    }

    /**
     * Replaces the configurations, as the user edited them, and keeps them.
     */
    public void update(RunConfigurations changed) {
        configurations = changed;
        save();
        view.configurationsChanged(configurations);
    }

    /**
     * Chooses the configuration Run runs.
     */
    public void select(String name) {
        if ((name != null) && !name.equals(configurations.selected()) && (configurations.find(name) != null)) {
            update(configurations.select(name));
        }
    }

    /**
     * Runs the selected configuration; says so when there is none.
     */
    public Run runSelected() {
        var selected = configurations.selectedConfiguration();
        if (selected == null) {
            view.showMessage("No run configuration yet: Run › Run Current File (Ctrl+Shift+F10) makes one");
            return null;
        }
        return run(selected);
    }

    /**
     * Debugs the selected configuration; says so when there is none.
     */
    public Run debugSelected() {
        var selected = configurations.selectedConfiguration();
        if (selected == null) {
            view.showMessage("No run configuration yet: Run › Debug Current File (Ctrl+Shift+F9) makes one");
            return null;
        }
        return debug(selected);
    }

    /**
     * Debugs a {@code .java} file, with the configuration made for it or a new one, as {@link #runFile} runs it.
     */
    public Run debugFile(Path file) {
        var configuration = configurationFor(file);
        update(configurations.put(configuration));
        return debug(configuration);
    }

    /**
     * Attaches the debugger to a JVM listening at an address, with the configuration that attaches there, or a new one.
     */
    public Run attach(String address) {
        RunConfiguration configuration = null;
        for (var each : configurations.list()) {
            if ((each.kind() == RunConfiguration.Kind.ATTACH) && each.debugAddress().equals(address)) {
                configuration = each;
            }
        }
        if (configuration == null) {
            configuration = RunConfiguration.attachTo(configurations.freeName("Attach " + address), address);
        }
        update(configurations.put(configuration));
        return debug(configuration);
    }

    /**
     * Runs a {@code .java} file: with the configuration already made for it, else with a new one, which is kept and
     * selected. A file among a Maven or Gradle module's sources runs on the module's classpath; any other file with the
     * source launcher.
     */
    public Run runFile(Path file) {
        var configuration = configurationFor(file);
        update(configurations.put(configuration));
        return run(configuration);
    }

    /**
     * Runs, or debugs, tests of a file or folder: those {@code selectors} name, or all there with none. The configuration
     * for it is made if there is none, temporary, and selected.
     */
    public Run runTests(Path file, List<TestSelector> selectors, boolean debug) {
        var configuration = testConfigurationFor(file, selectors);
        update(configurations.put(configuration));
        return start(configuration, debug);
    }

    /**
     * The configuration that runs tests of a file or folder: one already made for them, else a new one named after them.
     */
    public RunConfiguration testConfigurationFor(Path file, List<TestSelector> selectors) {
        var relative = JavaFiles.relative(root, file);
        var tests = TestSelector.format(selectors);
        for (var each : configurations.list()) {
            if ((each.kind() == RunConfiguration.Kind.TEST) && each.file().equals(relative) && each.tests().equals(tests)) {
                return each;
            }
        }
        String name;
        if (!selectors.isEmpty()) {
            name = selectors.getFirst().label() + ((selectors.size() == 1) ? "" : " and " + (selectors.size() - 1) + " more");
        } else if (Files.isDirectory(file)) {
            name = "Tests in " + (relative.isEmpty() ? file.getFileName() : relative);
        } else {
            name = MoreFiles.getNameWithoutExtension(file);
        }
        return RunConfiguration.ofTests(configurations.freeName(name), relative, tests);
    }

    /**
     * Runs again, in the mode they ran in, the tests of a run that failed. Does nothing when none did.
     */
    public Run rerunFailed(Run run) {
        var failed = (run.tests() == null) ? List.<TestSelector>of() : run.tests().failedSelectors();
        return failed.isEmpty() ? null : start(run.configuration(), run.isDebug(), failed);
    }

    /**
     * The configuration that runs a file: one already made for it, else a new one named after its class.
     */
    public RunConfiguration configurationFor(Path file) {
        var relative = JavaFiles.relative(root, file);
        for (var each : configurations.list()) {
            if (each.file().equals(relative) && (each.kind() != RunConfiguration.Kind.TEST)) {
                return each;
            }
        }
        var module = JavaFiles.module(root, file);
        var useBuild = (module != null) && JavaFiles.isModuleSource(module, file);
        var kind = useBuild ? RunConfiguration.Kind.BUILD : RunConfiguration.Kind.SOURCE_FILE;
        var name = file.getFileName().toString().replaceFirst("\\.java$", "");
        return RunConfiguration.of(configurations.freeName(name), kind, relative);
    }

    /**
     * Starts a run of a configuration. Call on the event dispatch thread. A configuration that attaches to a JVM is
     * debugged, as there is nothing else to do with it.
     */
    public Run run(RunConfiguration configuration) {
        return start(configuration, configuration.kind() == RunConfiguration.Kind.ATTACH);
    }

    /**
     * Starts a run of a configuration under the debugger. Call on the event dispatch thread.
     */
    public Run debug(RunConfiguration configuration) {
        return start(configuration, true);
    }

    private Run start(RunConfiguration configuration, boolean debug) {
        return start(configuration, debug, List.of());
    }

    private Run start(RunConfiguration configuration, boolean debug, List<TestSelector> only) {
        var run = new Run(runIds.incrementAndGet(), configuration, debug, only, running.withDetail(configuration.name()));
        runs.add(run);
        view.started(run);
        var folder = root;
        // The program, and the build tool compiling for it, count for the run in the Activity Monitor.
        var thread = CpuUse.virtualThreads("run-" + configuration.name(), running.withDetail(configuration.name()))
            .newThread(() -> work(run, folder));
        synchronized (run.lock) {
            run.worker = thread;
        }
        thread.start();
        return run;
    }

    /**
     * The work running in the background that the user may be waiting on.
     */
    public Activities activities() {
        return activities;
    }

    /**
     * Stops a run: its program and its children, or the build tool still compiling for it. A JVM the debugger attached
     * to is left running: the debugger detaches from it.
     */
    public void stop(Run run) {
        synchronized (run.lock) {
            if (run.stopped || !run.running) {
                return;
            }
            run.stopped = true;
            if (run.process != null) {
                run.process.stop();
            } else if (run.session != null) {
                var session = run.session;
                Thread.ofVirtual().name("debug-detach").start(session::detach);
            } else if (run.worker != null) {
                // Interrupting the build tool's wait kills it.
                run.worker.interrupt();
            }
        }
    }

    /**
     * Types a line into a run's program, shown in its console as typed.
     */
    public void input(Run run, String text) {
        RunningProcess process;
        synchronized (run.lock) {
            process = run.process;
        }
        if ((process == null) || !process.isAlive()) {
            return;
        }
        emit(run, text, Output.INPUT);
        try {
            process.write(text);
        } catch (IOException e) {
            emit(run, "Cannot write to the program: " + e.getMessage() + "\n", Output.SYSTEM);
        }
    }

    /**
     * Closes a run's program's input, as Ctrl+D does in a terminal.
     */
    public void closeInput(Run run) {
        RunningProcess process;
        synchronized (run.lock) {
            process = run.process;
        }
        if (process != null) {
            try {
                process.closeInput();
            } catch (IOException _) {
                // The program no longer reads its input: nothing to close.
            }
        }
    }

    public Breakpoints breakpoints() {
        return breakpoints;
    }

    /**
     * Adds a breakpoint at a line of a file (counted from 1), or removes the one there, and keeps the change; debugged
     * programs get it at once.
     */
    public void toggleBreakpoint(Path file, int line) {
        changeBreakpoints(breakpoints.toggle(file, line));
    }

    /**
     * Keeps a file's breakpoints on their lines as its text is edited: {@code removed} lines from {@code first}
     * (counted from 0) were replaced by {@code inserted} lines.
     */
    public void linesChanged(Path file, int first, int removed, int inserted) {
        if ((removed == inserted) || breakpoints.lines(file).isEmpty()) {
            return;
        }
        var changed = breakpoints.linesChanged(file, first, removed, inserted);
        if (!changed.equals(breakpoints)) {
            changeBreakpoints(changed);
        }
    }

    /**
     * Gives the breakpoint of a line of a file (counted from 1) a condition, adding one when the line has none; an
     * empty condition makes it stop always.
     */
    public void setCondition(Path file, int line, String condition) {
        changeBreakpoints(breakpoints.withCondition(file, line, condition));
    }

    /**
     * Replaces the breakpoints with those edited in the breakpoints dialog, and keeps them.
     */
    public void setBreakpoints(Breakpoints changed) {
        if (!changed.equals(breakpoints)) {
            changeBreakpoints(changed);
        }
    }

    private void changeBreakpoints(Breakpoints changed) {
        breakpoints = changed;
        if (root != null) {
            try {
                changed.save(root);
            } catch (IOException e) {
                view.showMessage("Cannot keep the breakpoints: " + e.getMessage());
            }
        }
        view.breakpointsChanged(changed);
        for (var run : runs) {
            var session = run.session();
            if (session != null) {
                run.commands.execute(() -> {
                    session.setBreakpoints(sourceLines(changed));
                    session.setExceptionBreakpoints(changed.exceptions());
                });
            }
        }
    }

    /**
     * Lets a stopped program run on.
     */
    public void resume(Run run) {
        command(run, DebugSession::resume);
    }

    /**
     * Stops a debugged program wherever it is.
     */
    public void pause(Run run) {
        command(run, DebugSession::pause);
    }

    /**
     * Steps a stopped thread into the call on its line, over the line, or out of its method.
     */
    public void step(Run run, long threadId, DebugSession.Step how) {
        command(run, session -> session.step(threadId, how));
    }

    /**
     * Lets a stopped program run until it reaches a line of a file (counted from 1).
     */
    public void runToLine(Run run, Path file, int line) {
        command(run, session -> {
            var target = sourceLine(file, line);
            if ((target != null) && !session.runTo(target)) {
                emit(run, "No loaded class has code on line " + line + " of " + file.getFileName() + "\n", Output.SYSTEM);
            }
        });
    }

    /**
     * Compiles the project's files changed since a debugged program was compiled, and puts their code in place of that of
     * the classes it has loaded, without a restart. The JVM takes changes inside methods only; when it refuses, the program
     * is left as it was, and the console and the window say why. Does nothing while a reload is going on.
     */
    public void reload(Run run) {
        var session = run.session();
        var folder = root;
        if ((session == null) || !run.reloading.compareAndSet(false, true)) {
            return;
        }
        Thread.ofVirtual().name("reload-" + run.id()).start(() -> {
            try (var _ = activities.start("Reloading changed classes")) {
                var said = reload(run, session, folder);
                emit(run, said + "\n", Output.SYSTEM);
                SwingUtilities.invokeLater(() -> view.showMessage(said));
            } catch (IOException | RuntimeException e) {
                emit(run, "Cannot reload: " + describe(e) + "\n", Output.ERROR);
                SwingUtilities.invokeLater(() -> view.showMessage("Cannot reload the changed classes: " + describe(e)));
            } finally {
                run.reloading.set(false);
            }
        });
    }

    private String reload(Run run, DebugSession session, Path folder) throws IOException {
        var began = System.currentTimeMillis();
        var roots = new ArrayList<Path>(sourceRoots.get());
        var configuration = run.configuration();
        if (!configuration.file().isEmpty()) {
            var file = JavaFiles.resolve(folder, configuration.file());
            var root = Files.isRegularFile(file) ? JavaFiles.sourceRoot(file) : null;
            if ((root != null) && !roots.contains(root)) {
                roots.add(root);
            }
        }
        var changed = JavaFiles.changedSince(roots, run.compiledAt);
        if (changed.isEmpty()) {
            return "Nothing to reload: no Java file changed since the program was compiled";
        }
        var release = 0;
        for (var file : changed) {
            var packageName = JavaFiles.packageName(file);
            var name = MoreFiles.getNameWithoutExtension(file);
            var loaded = session.releaseOf(packageName.isEmpty() ? name : packageName + "." + name);
            release = (loaded == 0) ? release : loaded;
        }
        var known = run.classpath;
        var classes = Files.createTempDirectory("decaf4j-reload");
        try {
            var classpath = (known == null) ? libraryClasspath.get() : known;
            var compile = Launch.recompile(folder, jdk(configuration), release, changed, roots, classpath, classes);
            var names = changed.stream().map(file -> JavaFiles.relative(folder, file)).limit(NAMED_AT_MOST).toList();
            var more = (changed.size() > names.size()) ? " and " + (changed.size() - names.size()) + " more" : "";
            emit(run, "Compiling " + String.join(", ", names) + more + "\n", Output.SYSTEM);
            var compiled = Processes.run("javac", compile.command(), compile.directory(), "", COMPILE_TIMEOUT, environment, null);
            if (!compiled.ok()) {
                emit(run, compiled.errors() + compiled.out(), Output.ERROR);
                return "Nothing was reloaded: the changed files do not compile";
            }
            var made = new LinkedHashMap<String, byte[]>();
            try (var files = Files.walk(classes)) {
                for (var file : files.filter(each -> each.toString().endsWith(".class")).sorted().toList()) {
                    var name = classes.relativize(file).toString().replace(File.separatorChar, '.');
                    made.put(name.substring(0, name.length() - ".class".length()), Files.readAllBytes(file));
                }
            }
            var result = session.reload(made);
            if (result.refused() != null) {
                return "Nothing was reloaded: a running JVM takes changes inside methods only, and " + result.refused() +
                    ". Run the program again to have them";
            }
            keep(run, made);
            run.compiledAt = began;
            return reloaded(result);
        } finally {
            deleteTree(classes);
        }
    }

    /**
     * Puts new classes where a program compiled by decaf4j loads its classes from, so that those it has not loaded yet are
     * new too. A build's output is left to the build, which may do more to classes than compile them.
     */
    private static void keep(Run run, Map<String, byte[]> classes) throws IOException {
        Path own;
        synchronized (run.lock) {
            own = run.scratch;
        }
        if ((own == null) || (run.classpath == null)) {
            return;
        }
        var folder = run.classpath.stream()
            .filter(entry -> entry.startsWith(own))
            .findFirst()
            .orElse(null);
        if (folder == null) {
            return;
        }
        for (var entry : classes.entrySet()) {
            var file = folder.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }
    }

    private static String reloaded(Reload result) {
        var classes = result.reloaded();
        if (classes.isEmpty()) {
            return "Nothing to reload: the program has not loaded the changed classes yet";
        }
        var count = (classes.size() == 1) ? "1 class: " : classes.size() + " classes: ";
        var names = classes.stream().limit(NAMED_AT_MOST).toList();
        return "Reloaded " + count + String.join(", ", names) + ((classes.size() > names.size()) ? "…" : "");
    }

    /**
     * A thread's stack, for when the user picks another thread.
     */
    public void frames(Run run, long threadId, Consumer<List<Frame>> answer) {
        ask(run, session -> session.frames(threadId), answer, _ -> List.of());
    }

    /**
     * What a frame of a stopped thread can see.
     */
    public void variables(Run run, long threadId, int frame, Consumer<List<Variable>> answer) {
        ask(run, session -> session.variables(threadId, frame), answer, message -> List.of(Variable.message("", message, true)));
    }

    /**
     * The rows a variable opens onto.
     */
    public void children(Run run, long threadId, Variable parent, Consumer<List<Variable>> answer) {
        ask(run, session -> session.children(threadId, parent), answer, message -> List.of(Variable.message("", message, true)));
    }

    /**
     * Works out an expression in a frame of a stopped thread.
     */
    public void evaluate(Run run, long threadId, int frame, String expression, Consumer<Variable> answer) {
        ask(run, session -> session.evaluate(threadId, frame, expression), answer, message -> Variable.message(expression, message, true));
    }

    /**
     * Sets a variable, a field or an array element to the value of an expression worked out in a frame of a stopped
     * thread. The answer is the row as it is now, or, when the value could not be set, an error row saying why.
     */
    public void setValue(Run run, long threadId, int frame, Variable variable, String expression, Consumer<Variable> answer) {
        ask(
            run,
            session -> session.setValue(threadId, frame, variable, expression),
            answer,
            message -> Variable.message(variable.name(), message, true)
        );
    }

    /**
     * A row as it is now, for what changed in its value, such as an element set; the row as it was when that fails.
     */
    public void refresh(Run run, long threadId, Variable variable, Consumer<Variable> answer) {
        ask(run, session -> session.refresh(threadId, variable), answer, _ -> variable);
    }

    /**
     * Has a debugged run's own thread do something with its session, reporting what goes wrong in its console.
     */
    private void command(Run run, Consumer<DebugSession> action) {
        var session = run.session();
        if (session == null) {
            return;
        }
        run.commands.execute(() -> {
            try {
                action.accept(session);
            } catch (RuntimeException e) {
                emit(run, "Debugger: " + describe(e) + "\n", Output.SYSTEM);
            }
        });
    }

    /**
     * Has a debugged run's own thread ask its session something, and answers on the event dispatch thread; what goes
     * wrong becomes the answer {@code failed} makes of its message.
     */
    private <T> void ask(Run run, Function<DebugSession, T> question, Consumer<T> answer, Function<String, T> failed) {
        var session = run.session();
        if (session == null) {
            return;
        }
        run.commands.execute(() -> {
            T result;
            try {
                result = question.apply(session);
            } catch (RuntimeException e) {
                result = failed.apply(describe(e));
            }
            var answered = result;
            SwingUtilities.invokeLater(() -> answer.accept(answered));
        });
    }

    private static String describe(Exception e) {
        var message = e.getMessage();
        return ((message == null) || message.isBlank()) ? e.getClass().getSimpleName() : message;
    }

    /**
     * The breakpoints as the program sees them, by package and source file name. Reads the files for their packages,
     * so call off the event dispatch thread; a file that cannot be read is left out.
     */
    private static List<SourceLine> sourceLines(Breakpoints breakpoints) {
        var lines = new ArrayList<SourceLine>();
        var packages = new HashMap<Path, String>();
        for (var each : breakpoints.sorted()) {
            var packageName = packages.computeIfAbsent(each.file(), RunController::packageOrNull);
            if (packageName != null) {
                lines.add(new SourceLine(packageName, each.file().getFileName().toString(), each.line(), each.condition()));
            }
        }
        return lines;
    }

    private static SourceLine sourceLine(Path file, int line) {
        var packageName = packageOrNull(file);
        return (packageName == null) ? null : new SourceLine(packageName, file.getFileName().toString(), line);
    }

    private static String packageOrNull(Path file) {
        try {
            return JavaFiles.packageName(file);
        } catch (IOException _) {
            return null;
        }
    }

    /**
     * The runs whose programs are still running, oldest first.
     */
    public List<Run> active() {
        return runs.stream().filter(Run::isRunning).toList();
    }

    /**
     * Stops every run, as the window closes.
     */
    public void close() {
        for (var run : List.copyOf(runs)) {
            stop(run);
        }
    }

    private void save() {
        if (root == null) {
            return;
        }
        try {
            configurations.save(root);
        } catch (IOException e) {
            view.showMessage("Cannot keep the run configurations: " + e.getMessage());
        }
    }

    /**
     * Builds the classpath when the configuration needs one, then starts the program; runs on the run's own thread.
     */
    private void work(Run run, Path folder) {
        if (run.configuration().kind() == RunConfiguration.Kind.ATTACH) {
            attach(run);
            return;
        }
        DebugSession.Listening listening = null;
        TestLink link = null;
        try {
            if (run.tests != null) {
                link = new TestLink();
            }
            var tests = link;
            var heard = new CountDownLatch((tests == null) ? 0 : 1);
            Launch launch;
            // Compiling for the run, by the build or for the debugger, can take a while; the program itself is the run panel's.
            try (var _ = activities.start("Preparing " + run.configuration().name())) {
                launch = (tests == null) ? launch(run, folder) : launchTests(run, folder, tests);
            }
            if (launch == null) {
                end(run, null);
                return;
            }
            if (run.debug) {
                listening = DebugSession.listen();
                launch = launch.withDebugger(listening.address());
            }
            run.classpath = launch.classpath();
            emit(run, launch.commandLine() + "\n", Output.SYSTEM);
            var listener = new RunningProcess.Listener() {
                @Override
                public void output(String text, boolean error) {
                    emit(run, text, error ? Output.ERROR : Output.OUT);
                }

                @Override
                public void exited(int exitCode) {
                    awaitQuietly(heard);
                    var how = wasStopped(run) ? "Process stopped, exit code " : "Process finished with exit code ";
                    emit(run, "\n" + how + exitCode + "\n", Output.SYSTEM);
                    end(run, exitCode);
                }
            };
            synchronized (run.lock) {
                if (run.stopped) {
                    emit(run, "Stopped\n", Output.SYSTEM);
                    end(run, null);
                    return;
                }
                var env = new HashMap<String, String>(environment);
                env.putAll(launch.environment());
                run.process = RunningProcess.start(launch.command(), launch.directory(), env, listener);
            }
            if (tests != null) {
                RunningProcess process;
                synchronized (run.lock) {
                    process = run.process;
                }
                // The link is closed by the thread that reads it.
                link = null;
                Thread.ofVirtual().name("tests-" + run.id()).start(() -> hear(run, tests, process, heard));
            }
            if (listening != null) {
                connect(run, listening);
            }
        } catch (IOException | RuntimeException e) {
            var message = wasStopped(run) ? "Stopped" : e.getMessage();
            emit(run, message + "\n", wasStopped(run) ? Output.SYSTEM : Output.ERROR);
            boolean started;
            synchronized (run.lock) {
                started = run.process != null;
            }
            if (!started) {
                // A program that started ends when its process exits.
                end(run, null);
            }
        } finally {
            if (listening != null) {
                listening.close();
            }
            closeQuietly(link);
        }
    }

    /**
     * Passes on what a run's tests say, until their JVM hangs up.
     */
    private void hear(Run run, TestLink link, RunningProcess process, CountDownLatch heard) {
        try {
            link.read(process::isAlive, event -> post(run, new Tested(event)));
        } catch (IOException | IllegalArgumentException e) {
            emit(run, "Cannot follow the tests any more: " + describe(e) + "\n", Output.ERROR);
        } finally {
            closeQuietly(link);
            heard.countDown();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(LAST_WORDS_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(TestLink link) {
        if (link != null) {
            try {
                link.close();
            } catch (IOException _) {
                // It is not listened to any more either way.
            }
        }
    }

    /**
     * Waits for a program started under the debugger to connect, then sets the breakpoints and lets it run. When it
     * cannot connect, the program is stopped, as it would wait for the debugger forever.
     */
    private void connect(Run run, DebugSession.Listening listening) throws IOException {
        RunningProcess process;
        synchronized (run.lock) {
            process = run.process;
        }
        DebugSession session;
        try {
            session = listening.accept(() -> process.isAlive() && !wasStopped(run));
        } catch (IOException e) {
            if (process.isAlive() && !wasStopped(run)) {
                process.stop();
                throw e;
            }
            return;
        }
        synchronized (run.lock) {
            run.session = session;
        }
        emit(run, "Connected to the program, at " + listening.address() + "\n", Output.SYSTEM);
        session.start(sessionListener(run, session), sourceLines(breakpoints), breakpoints.exceptions());
    }

    /**
     * Attaches the debugger to a JVM already running; the run lasts until the debugger detaches or the JVM ends.
     */
    private void attach(Run run) {
        var configuration = run.configuration();
        try {
            var host = configuration.debugHost();
            var port = configuration.debugPort();
            emit(run, "Attaching the debugger to " + host + ":" + port + "\n", Output.SYSTEM);
            var session = DebugSession.attach(host, port, ATTACH_TIMEOUT_MILLIS);
            synchronized (run.lock) {
                if (run.stopped) {
                    session.detach();
                    emit(run, "Stopped\n", Output.SYSTEM);
                    end(run, null);
                    return;
                }
                run.session = session;
            }
            emit(run, "Connected to " + session.description() + " at " + host + ":" + port + "\n", Output.SYSTEM);
            session.start(sessionListener(run, session), sourceLines(breakpoints), breakpoints.exceptions());
        } catch (IOException | RuntimeException e) {
            emit(run, (wasStopped(run) ? "Stopped" : describe(e)) + "\n", wasStopped(run) ? Output.SYSTEM : Output.ERROR);
            end(run, null);
        }
    }

    /**
     * Passes what a run's debugger reports to the window. A run that attached ends when its debugger does; a program
     * started here ends when its process exits.
     */
    private DebugSession.Listener sessionListener(Run run, DebugSession session) {
        return new DebugSession.Listener() {
            @Override
            public void paused(Pause pause) {
                SwingUtilities.invokeLater(() -> {
                    if (run.running) {
                        run.pause = pause;
                        view.paused(run, pause);
                    }
                });
            }

            @Override
            public void resumed() {
                SwingUtilities.invokeLater(() -> {
                    run.pause = null;
                    view.resumed(run);
                });
            }

            @Override
            public void message(String text) {
                emit(run, text + "\n", Output.SYSTEM);
            }

            @Override
            public void ended() {
                if (session.isAttached()) {
                    emit(run, "\nDisconnected from the JVM\n", Output.SYSTEM);
                    end(run, null);
                } else {
                    resumed();
                }
            }
        };
    }

    /**
     * The command for a run; null when it was stopped while the build tool ran. Throws when it cannot run.
     */
    private Launch launch(Run run, Path folder) throws IOException {
        var configuration = run.configuration();
        if (folder == null) {
            throw new IOException("Open a project folder first");
        }
        var project = settings;
        var jdk = jdk(configuration);
        var file = configuration.file().isEmpty() ? null : JavaFiles.resolve(folder, configuration.file());
        if (configuration.kind() == RunConfiguration.Kind.SOURCE_FILE) {
            if ((file == null) || !Files.isRegularFile(file)) {
                throw new IOException("No such file: " + ((file == null) ? "(none chosen)" : file));
            }
            var withProject = Launch.withProject(configuration, project.languageLevel(), jdk, projectLibraries);
            return run.debug ? compileForDebugging(run, withProject, folder, jdk) : Launch.sourceFile(withProject, folder, jdk);
        }
        var module = (file == null) ? folder : JavaFiles.module(folder, file);
        if (module == null) {
            module = folder;
        }
        var tool = BuildTool.of(folder);
        if (tool == null) {
            throw new IOException(folder + " has no Maven, Gradle or sbt build: run the file as a Java file instead");
        }
        var mainClass = configuration.mainClass();
        if (mainClass.isEmpty()) {
            if ((file == null) || !Files.isRegularFile(file)) {
                throw new IOException("Choose a file or name a main class to run");
            }
            mainClass = JavaFiles.mainClass(file);
        }
        var tests = (file != null) && JavaFiles.isTest(module, file);
        var moduleName = module.equals(folder) ? folder.getFileName().toString() : JavaFiles.relative(folder, module);
        var scope = tests ? " with its tests" : "";
        emit(run, "Compiling " + moduleName + scope + " with " + tool.label() + "\n", Output.SYSTEM);
        var importer = BuildImporter.of(tool, environment);
        var classpath = importer.classpath(folder, module, tests, jdk.home(), line -> emit(run, line + "\n", buildOutput(line)));
        if (wasStopped(run)) {
            return null;
        }
        return Launch.mainClass(configuration, folder, module, runtime(run, jdk, classpath, tool), classpath.entries(), mainClass);
    }

    private Jdk jdk(RunConfiguration configuration) throws IOException {
        var project = settings;
        Jdk projectJdk = null;
        if (configuration.jdkHome().isEmpty()) {
            projectJdk = Jdk.chosen(project.jdkHome(), project.jdkVersion(), () -> Jdk.installed(environment));
        }
        return Launch.jdk(configuration, projectJdk, environment);
    }

    /**
     * The JDK to run a module's classes on: {@code jdk}, unless the build compiled them with a newer one and the
     * configuration names none, as they may not load on an older one.
     */
    private Jdk runtime(Run run, Jdk jdk, RunClasspath classpath, BuildTool tool) {
        var compiler = classpath.jdk();
        if (!run.configuration().jdkHome().isEmpty() || (compiler == null) || (compiler.feature() <= jdk.feature())) {
            return jdk;
        }
        emit(run, "Running on Java " + compiler.version() + ", which " + tool.label() + " compiled with\n", Output.SYSTEM);
        return compiler;
    }

    /**
     * The command that runs a configuration's tests, compiled by the module's build or, in a project without one, by
     * javac with the project's libraries; null when the run was stopped meanwhile. Throws when they cannot run.
     */
    private Launch launchTests(Run run, Path folder, TestLink link) throws IOException {
        if (folder == null) {
            throw new IOException("Open a project folder first");
        }
        var configuration = run.configuration();
        var at = JavaFiles.resolve(folder, configuration.file());
        if (!Files.exists(at)) {
            throw new IOException("No such file or folder: " + at);
        }
        var jdk = jdk(configuration);
        var selectors = run.only.isEmpty() ? TestSelector.parse(configuration.tests()) : run.only;
        if (selectors.isEmpty()) {
            selectors = List.of(allIn(at));
        }
        var tool = BuildTool.of(folder);
        var scratch = scratch(run, "decaf4j-tests");
        var directory = folder;
        List<Path> classpath;
        if (tool == null) {
            classpath = compileTests(run, folder, at, jdk, scratch);
        } else {
            // A folder with a build of its own is a module, which JavaFiles finds from a file in it.
            var module = JavaFiles.module(folder, Files.isDirectory(at) ? at.resolve("any") : at);
            directory = (module == null) ? folder : module;
            var set = JavaFiles.testSourceSet(directory, at);
            var name = directory.equals(folder) ? folder.getFileName().toString() : JavaFiles.relative(folder, directory);
            emit(run, "Compiling " + name + " with its tests with " + tool.label() + "\n", Output.SYSTEM);
            var built = BuildImporter.of(tool, environment)
                .testClasspath(
                    folder,
                    directory,
                    (set == null) ? "test" : set,
                    jdk.home(),
                    line -> emit(run, line + "\n", buildOutput(line))
                );
            jdk = runtime(run, jdk, built, tool);
            classpath = new ArrayList<>(built.entries());
        }
        if ((classpath == null) || wasStopped(run)) {
            return null;
        }
        var maven = ProjectLibraries.standard(environment);
        classpath.addAll(TestLibraries.missing(classpath, maven, line -> emit(run, line + "\n", Output.SYSTEM)));
        var lines = new ArrayList<String>();
        var searched = false;
        for (var selector : selectors) {
            var isPackage = selector instanceof TestSelector.Package;
            searched |= isPackage;
            if (!isPackage || !selector.equals(new TestSelector.Package(""))) {
                lines.add(selector.line());
            }
        }
        if (searched) {
            // The folders of classes that are the module's own, among which are its tests'.
            for (var entry : classpath) {
                if (Files.isDirectory(entry) && (entry.startsWith(directory) || entry.startsWith(scratch))) {
                    lines.add("root\t" + entry);
                }
            }
        }
        var selection = Files.write(scratch.resolve("selection.txt"), lines);
        var arguments = List.of(Integer.toString(link.port()), link.token(), selection.toString());
        return wasStopped(run) ? null : Launch.tests(configuration, folder, directory, jdk, classpath, arguments);
    }

    /**
     * What selects all tests of a file or a folder: the file's class; the folder's package, or everything when packages
     * start at the folder or below it.
     */
    private static TestSelector allIn(Path at) throws IOException {
        if (!Files.isDirectory(at)) {
            return new TestSelector.Type(JavaFiles.mainClass(at));
        }
        var files = JavaFiles.below(at);
        if (files.isEmpty()) {
            throw new IOException("There are no Java files in " + at);
        }
        var sourceRoot = JavaFiles.sourceRoot(files.getFirst());
        if (!at.startsWith(sourceRoot) || at.equals(sourceRoot)) {
            return new TestSelector.Package("");
        }
        return new TestSelector.Package(sourceRoot.relativize(at).toString().replace(File.separatorChar, '.'));
    }

    /**
     * Compiles the tests of a file or folder, with the project's own classes they use, into a scratch folder; returns the
     * classpath to run them with, or null when the run was stopped meanwhile.
     */
    private List<Path> compileTests(Run run, Path folder, Path at, Jdk jdk, Path scratch) throws IOException {
        var files = Files.isDirectory(at) ? JavaFiles.below(at) : List.of(at);
        if (files.isEmpty()) {
            throw new IOException("There are no Java files in " + at);
        }
        var roots = new ArrayList<Path>();
        roots.add(JavaFiles.sourceRoot(files.getFirst()));
        for (var each : sourceRoots.get()) {
            if (!roots.contains(each)) {
                roots.add(each);
            }
        }
        var classes = Files.createDirectories(scratch.resolve("classes"));
        var libraries = projectLibraries;
        var compile = Launch.compile(folder, jdk, settings.languageLevel(), files, roots, libraries, classes);
        if (!compile(run, compile)) {
            return null;
        }
        var classpath = new ArrayList<Path>();
        classpath.add(classes);
        // Files the tests read as resources lie beside the sources.
        classpath.addAll(roots);
        classpath.addAll(libraries);
        return classpath;
    }

    /**
     * A temporary folder for a run, removed when it ends.
     */
    private static Path scratch(Run run, String name) throws IOException {
        var scratch = Files.createTempDirectory(name);
        synchronized (run.lock) {
            run.scratch = scratch;
        }
        return scratch;
    }

    /**
     * Compiles a file the source launcher would run with {@code javac -g} into a scratch folder, removed when the run
     * ends, so the debugger sees its local variables; returns the command that runs it from there, or null when the run
     * was stopped meanwhile.
     */
    private Launch compileForDebugging(Run run, RunConfiguration configuration, Path folder, Jdk jdk) throws IOException {
        var classes = scratch(run, "decaf4j-debug");
        var compiled = Launch.compiledSourceFile(configuration, folder, jdk, classes);
        return compile(run, compiled.compile()) ? compiled.run() : null;
    }

    /**
     * Runs javac for a run, with what it says in the run's console; false when the run was stopped meanwhile. Throws when
     * the code does not compile.
     */
    private boolean compile(Run run, Launch compile) throws IOException {
        emit(run, compile.commandLine() + "\n", Output.SYSTEM);
        var exit = new CompletableFuture<Integer>();
        var listener = new RunningProcess.Listener() {
            @Override
            public void output(String text, boolean error) {
                emit(run, text, Output.ERROR);
            }

            @Override
            public void exited(int exitCode) {
                exit.complete(exitCode);
            }
        };
        var javac = RunningProcess.start(compile.command(), compile.directory(), environment, listener);
        try {
            var code = exit.get();
            if (code != 0) {
                throw new IOException("javac failed with exit code " + code);
            }
        } catch (InterruptedException _) {
            javac.stop();
            return false;
        } catch (ExecutionException e) {
            throw new IOException("javac failed: " + e.getCause().getMessage(), e);
        }
        return !wasStopped(run);
    }

    private static Output buildOutput(String line) {
        return (line.startsWith("[ERROR]") || line.contains(": error:")) ? Output.ERROR : Output.SYSTEM;
    }

    private static void deleteTree(Path folder) {
        try {
            MoreFiles.deleteRecursively(folder, RecursiveDeleteOption.ALLOW_INSECURE);
        } catch (IOException _) {
            // Left in the temporary folder, which the system clears.
        }
    }

    private static boolean wasStopped(Run run) {
        synchronized (run.lock) {
            return run.stopped;
        }
    }

    /**
     * Hands text to the console. Output can come faster than the window draws it, so pieces queue up and the window
     * gets them in one go, at most one hand-over waiting at a time.
     */
    private void emit(Run run, String text, Output kind) {
        post(run, new Piece(text, kind));
    }

    private void post(Run run, Item item) {
        run.pending.add(item);
        if (run.flushScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> flush(run));
        }
    }

    private void flush(Run run) {
        run.flushScheduled.set(false);
        if (run.tests != null) {
            flushTests(run);
            return;
        }
        var text = new StringBuilder();
        Output kind = null;
        for (var item = run.pending.poll(); item != null; item = run.pending.poll()) {
            if (!(item instanceof Piece piece)) {
                continue;
            }
            if ((kind != null) && (piece.kind() != kind)) {
                view.output(run, text.toString(), kind);
                text.setLength(0);
            }
            kind = piece.kind();
            text.append(piece.text());
        }
        if (kind != null) {
            view.output(run, text.toString(), kind);
        }
    }

    /**
     * Takes what a run of tests handed over into its results, at most a part of it at a time so that the window stays
     * alive while tests print much.
     */
    private void flushTests(Run run) {
        var printed = new ArrayList<TestResults.Piece>();
        for (var i = 0; i < FLUSHED_AT_ONCE; i++) {
            var item = run.pending.poll();
            if (item == null) {
                break;
            }
            var piece = switch (item) {
                case Tested(var event) -> run.tests.apply(event);
                case Piece(var text, var kind) -> run.tests.print(run.tests.root(), kindOf(kind), text);
            };
            if (piece != null) {
                printed.add(piece);
            }
        }
        view.tested(run, printed);
        if (!run.pending.isEmpty() && run.flushScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> flush(run));
        }
    }

    private static TestResults.Kind kindOf(Output kind) {
        return switch (kind) {
            case OUT -> TestResults.Kind.OUT;
            case ERROR -> TestResults.Kind.ERROR;
            case INPUT -> TestResults.Kind.INPUT;
            case SYSTEM -> TestResults.Kind.NOTE;
        };
    }

    private void end(Run run, Integer exitCode) {
        run.exitCode = exitCode;
        if (run.commands != null) {
            run.commands.shutdown();
        }
        Path scratch;
        synchronized (run.lock) {
            scratch = run.scratch;
            run.scratch = null;
        }
        if (scratch != null) {
            deleteTree(scratch);
        }
        SwingUtilities.invokeLater(() -> {
            // Output queued before the end is shown first.
            do {
                flush(run);
            } while (!run.pending.isEmpty());
            if (run.tests != null) {
                run.tests.end();
            }
            run.pause = null;
            run.running = false;
            runs.remove(run);
            view.finished(run);
        });
    }
}
