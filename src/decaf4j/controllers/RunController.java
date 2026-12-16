package decaf4j.controllers;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import decaf4j.buildtools.BuildImporter;
import decaf4j.buildtools.BuildTool;
import decaf4j.buildtools.Jdk;
import decaf4j.debug.Breakpoints;
import decaf4j.debug.DebugSession;
import decaf4j.debug.Frame;
import decaf4j.debug.Pause;
import decaf4j.debug.SourceLine;
import decaf4j.debug.Variable;
import decaf4j.models.ProjectSettings;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import decaf4j.process.RunningProcess;
import decaf4j.run.JavaFiles;
import decaf4j.run.Launch;
import decaf4j.run.RunConfiguration;
import decaf4j.run.RunConfigurations;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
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
        private final ConcurrentLinkedQueue<Piece> pending = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean flushScheduled = new AtomicBoolean();
        private Thread worker;
        private RunningProcess process;
        private DebugSession session;
        private Path scratch;
        private boolean stopped;
        private volatile boolean running = true;
        private volatile Integer exitCode;
        private volatile Pause pause;

        private Run(int id, RunConfiguration configuration, boolean debug, CpuUse.Use running) {
            this.id = id;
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

    private value record Piece(String text, Output kind) {
    }

    private static final int ATTACH_TIMEOUT_MILLIS = 10_000;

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
     * The configuration that runs a file: one already made for it, else a new one named after its class.
     */
    public RunConfiguration configurationFor(Path file) {
        var relative = JavaFiles.relative(root, file);
        for (var each : configurations.list()) {
            if (each.file().equals(relative)) {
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
        var run = new Run(runIds.incrementAndGet(), configuration, debug, running.withDetail(configuration.name()));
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
        try {
            Launch launch;
            // Compiling for the run, by the build or for the debugger, can take a while; the program itself is the run panel's.
            try (var _ = activities.start("Preparing " + run.configuration().name())) {
                launch = launch(run, folder);
            }
            if (launch == null) {
                end(run, null);
                return;
            }
            if (run.debug) {
                listening = DebugSession.listen();
                launch = launch.withDebugger(listening.address());
            }
            emit(run, launch.commandLine() + "\n", Output.SYSTEM);
            var listener = new RunningProcess.Listener() {
                @Override
                public void output(String text, boolean error) {
                    emit(run, text, error ? Output.ERROR : Output.OUT);
                }

                @Override
                public void exited(int exitCode) {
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
        Jdk projectJdk = null;
        if (configuration.jdkHome().isEmpty()) {
            projectJdk = Jdk.chosen(project.jdkHome(), project.jdkVersion(), () -> Jdk.installed(environment));
        }
        var jdk = Launch.jdk(configuration, projectJdk, environment);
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
        var compiler = classpath.jdk();
        if (configuration.jdkHome().isEmpty() && (compiler != null) && (compiler.feature() > jdk.feature())) {
            // Classes compiled on a newer JDK may not load on an older one.
            emit(run, "Running on Java " + compiler.version() + ", which " + tool.label() + " compiled with\n", Output.SYSTEM);
            jdk = compiler;
        }
        return Launch.mainClass(configuration, folder, module, jdk, classpath.entries(), mainClass);
    }

    /**
     * Compiles a file the source launcher would run with {@code javac -g} into a scratch folder, removed when the run
     * ends, so the debugger sees its local variables; returns the command that runs it from there, or null when the run
     * was stopped meanwhile.
     */
    private Launch compileForDebugging(Run run, RunConfiguration configuration, Path folder, Jdk jdk) throws IOException {
        var classes = Files.createTempDirectory("decaf4j-debug");
        synchronized (run.lock) {
            run.scratch = classes;
        }
        var compiled = Launch.compiledSourceFile(configuration, folder, jdk, classes);
        emit(run, compiled.compile().commandLine() + "\n", Output.SYSTEM);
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
        var compile = compiled.compile();
        var javac = RunningProcess.start(compile.command(), compile.directory(), environment, listener);
        try {
            var code = exit.get();
            if (code != 0) {
                throw new IOException("javac failed with exit code " + code);
            }
        } catch (InterruptedException _) {
            javac.stop();
            return null;
        } catch (ExecutionException e) {
            throw new IOException("javac failed: " + e.getCause().getMessage(), e);
        }
        return wasStopped(run) ? null : compiled.run();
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
        run.pending.add(new Piece(text, kind));
        if (run.flushScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> flush(run));
        }
    }

    private void flush(Run run) {
        run.flushScheduled.set(false);
        var text = new StringBuilder();
        Output kind = null;
        for (var piece = run.pending.poll(); piece != null; piece = run.pending.poll()) {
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
            flush(run);
            run.pause = null;
            run.running = false;
            runs.remove(run);
            view.finished(run);
        });
    }
}
