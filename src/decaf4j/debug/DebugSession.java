package decaf4j.debug;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import com.google.common.net.HostAndPort;
import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.Location;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;
import com.sun.jdi.connect.ListeningConnector;
import com.sun.jdi.connect.TransportTimeoutException;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.ExceptionEvent;
import com.sun.jdi.event.LocatableEvent;
import com.sun.jdi.event.StepEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.ClassPrepareRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.ExceptionRequest;
import com.sun.jdi.request.StepRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * A debugger connected to one JVM through the Java Debug Interface (JDI, the JDK's {@code jdk.jdi} module), over the
 * JDWP socket transport: either a program decaf4j started with a debug agent that connects back to it, or a JVM
 * already running with a debug port open (typically 5005) that decaf4j attaches to.
 *
 * <p>The session sets line breakpoints in classes as they load, and exception breakpoints on exception classes as they
 * load, and when the program stops (at a breakpoint, where an exception is thrown, after a step, or paused) every
 * thread is suspended and the listener hears where. A breakpoint with a condition stops only where the condition is
 * true, or cannot be worked out; it is worked out in the thread that reached the breakpoint, on a thread of its own, as
 * methods it calls may reach breakpoints the event thread must let go of. While stopped, the stack, variables and
 * expressions of the stopped thread can be read, and the program resumed or stepped: into calls, over them, or out of
 * the method. Steps skip the JDK's own classes. Variables, fields and array elements can be set.
 *
 * <p>Events are read on a virtual thread of the session's own. The other methods talk to the JVM over the socket and
 * block, so they are called off the event dispatch thread. Identity matters, so this is not a value class: each
 * session is one live connection.
 */
public final class DebugSession {

    /**
     * What the session reports, on its event thread.
     */
    public interface Listener {

        void paused(Pause pause);

        void resumed();

        /**
         * Something to show in the program's console, such as a breakpoint on a line without code.
         */
        void message(String text);

        /**
         * The connection ended: the program exited or was killed, or the debugger detached.
         */
        void ended();
    }

    /**
     * A port on this machine where decaf4j waits for a program it starts to connect: the program gets
     * {@code -agentlib:jdwp=transport=dt_socket,server=n,address=…}, so no port has to be agreed on beforehand and the
     * port is not open to other machines.
     */
    public static final class Listening implements AutoCloseable {

        private static final String ACCEPT_TIMEOUT_MILLIS = "500";

        private final ListeningConnector connector;
        private final Map<String, Connector.Argument> arguments;
        private final String address;

        private Listening(ListeningConnector connector, Map<String, Connector.Argument> arguments, String address) {
            this.connector = connector;
            this.arguments = arguments;
            this.address = address;
        }

        /**
         * Where the program connects, as {@code host:port}.
         */
        public String address() {
            return address;
        }

        /**
         * Waits for the program to connect, for as long as {@code waiting} says to (while its process is alive and not
         * stopped). Throws when it never connects.
         */
        public DebugSession accept(BooleanSupplier waiting) throws IOException {
            arguments.get("timeout").setValue(ACCEPT_TIMEOUT_MILLIS);
            while (waiting.getAsBoolean()) {
                try {
                    return new DebugSession(connector.accept(arguments), false);
                } catch (TransportTimeoutException _) {
                    // Not yet: look whether the program is still worth waiting for.
                } catch (IllegalConnectorArgumentsException e) {
                    throw new IOException("Cannot wait for the program: " + e.getMessage(), e);
                }
            }
            throw new IOException("The program ended before the debugger connected");
        }

        @Override
        public void close() {
            try {
                connector.stopListening(arguments);
            } catch (IOException | IllegalConnectorArgumentsException _) {
                // Nothing is listening any more: nothing to close.
            }
        }
    }

    /**
     * How far a step goes: into the call on the line, over the line, or out of the method.
     */
    public enum Step {
        INTO(StepRequest.STEP_INTO),
        OVER(StepRequest.STEP_OVER),
        OUT(StepRequest.STEP_OUT);

        private final int depth;

        Step(int depth) {
            this.depth = depth;
        }
    }

    /**
     * Classes whose code steps go through without stopping, as nobody debugs the JDK itself.
     */
    private static final List<String> STEP_EXCLUDES = List.of("java.*", "javax.*", "jdk.*", "sun.*", "com.sun.*");
    private static final String LINE = "decaf4j.line";
    private static final String RUN_TO = "decaf4j.runTo";
    private static final String EXCEPTION = "decaf4j.exception";

    /**
     * What the exception thrown is called in expressions and the variables, where an exception breakpoint stopped.
     */
    private static final String EXCEPTION_NAME = "exception";
    private static final int MAX_FRAMES = 1000;

    /**
     * The class file version of Java 1, from which each release counts up, and the minor version of classes that use preview
     * features.
     */
    private static final int JAVA_1_VERSION = 45;
    private static final int PREVIEW_MINOR_VERSION = 65535;
    private static final int MAX_MESSAGE = 200;

    /**
     * An event that would stop the program: the thread, why, the condition it stops on (empty for always), and the
     * exception thrown, if that is what it is.
     */
    private value record Stop(ThreadReference thread, String reason, String condition, ObjectReference exception) {
    }

    private final VirtualMachine vm;
    private final boolean attached;
    private final Object lock = new Object();
    private final Set<SourceLine> wanted = new LinkedHashSet<>();
    private final ListMultimap<SourceLine, BreakpointRequest> installed = ArrayListMultimap.create();
    private final Map<String, ClassPrepareRequest> preparing = new HashMap<>();
    private final List<BreakpointRequest> runTo = new ArrayList<>();
    private final List<ExceptionBreakpoint> exceptions = new ArrayList<>();
    private final ListMultimap<String, ExceptionRequest> exceptionRequests = ArrayListMultimap.create();
    private final Map<String, ClassPrepareRequest> exceptionPreparing = new HashMap<>();
    private final AtomicBoolean calling = new AtomicBoolean();
    private final AtomicBoolean ended = new AtomicBoolean();
    private Listener listener;

    /**
     * The thread the program stopped in, or null while it runs.
     */
    private volatile ThreadReference stopped;

    /**
     * Whether {@link #stopped} was stopped by an event, so methods can be called in it; not so after Pause.
     */
    private volatile boolean stoppedByEvent;

    /**
     * The exception thrown where the program stopped at an exception breakpoint, else null.
     */
    private volatile ObjectReference stoppedException;

    private DebugSession(VirtualMachine vm, boolean attached) {
        this.vm = vm;
        this.attached = attached;
    }

    /**
     * Starts waiting for a program to connect, on a free port of this machine's loopback address.
     */
    public static Listening listen() throws IOException {
        var connector = Bootstrap.virtualMachineManager().listeningConnectors().stream()
            .filter(each -> each.name().equals("com.sun.jdi.SocketListen"))
            .findFirst()
            .orElseThrow(() -> new IOException("This JDK has no socket debugger transport"));
        var arguments = connector.defaultArguments();
        arguments.get("port").setValue("0");
        arguments.get("localAddress").setValue("127.0.0.1");
        try {
            var address = connector.startListening(arguments);
            // The connector may name the machine rather than the address it listens on.
            var port = HostAndPort.fromString(address).getPort();
            return new Listening(connector, arguments, "127.0.0.1:" + port);
        } catch (IllegalConnectorArgumentsException e) {
            throw new IOException("Cannot listen for the debugger: " + e.getMessage(), e);
        }
    }

    /**
     * Attaches to a JVM whose debug agent listens at {@code host:port}. Throws when nothing answers there in time.
     */
    public static DebugSession attach(String host, int port, int timeoutMillis) throws IOException {
        var connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
            .filter(each -> each.name().equals("com.sun.jdi.SocketAttach"))
            .findFirst()
            .orElseThrow(() -> new IOException("This JDK has no socket debugger transport"));
        var arguments = connector.defaultArguments();
        arguments.get("hostname").setValue(host);
        arguments.get("port").setValue(Integer.toString(port));
        arguments.get("timeout").setValue(Integer.toString(timeoutMillis));
        try {
            return new DebugSession(connector.attach(arguments), true);
        } catch (IllegalConnectorArgumentsException e) {
            throw new IOException("Cannot attach to " + host + ":" + port + ": " + e.getMessage(), e);
        } catch (IOException e) {
            var reason = (e.getMessage() == null) ? e.getClass().getSimpleName() : e.getMessage();
            throw new IOException("Cannot attach to " + host + ":" + port + " (" + reason + "): is a JVM listening there, started with "
                + "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:" + port + "?", e);
        }
    }

    /**
     * The JVM's description, as {@code OpenJDK 64-Bit Server VM 25}.
     */
    public String description() {
        return vm.name() + " " + vm.version();
    }

    /**
     * Sets the breakpoints and starts reading events; the program, which a launched one is when it connects, then
     * runs.
     */
    public void start(Listener sessionListener, List<SourceLine> breakpoints, List<ExceptionBreakpoint> exceptionBreakpoints) {
        listener = sessionListener;
        setBreakpoints(breakpoints);
        setExceptionBreakpoints(exceptionBreakpoints);
        Thread.ofVirtual().name("debug-events").start(this::readEvents);
        if (attached) {
            // A JVM attached to may already be stopped where suspend=y left it: let it run.
            vm.resume();
        }
    }

    /**
     * Makes the breakpoints these lines, setting those that are new and clearing the rest.
     */
    public void setBreakpoints(List<SourceLine> lines) {
        synchronized (lock) {
            try {
                for (var line : List.copyOf(wanted)) {
                    if (!lines.contains(line)) {
                        remove(line);
                    }
                }
                List<ReferenceType> loaded = null;
                for (var line : lines) {
                    if (wanted.add(line)) {
                        if (loaded == null) {
                            loaded = vm.allClasses();
                        }
                        install(line, loaded);
                    }
                }
            } catch (VMDisconnectedException _) {
                // The program is gone: nothing to set.
            }
        }
    }

    /**
     * Makes the exception breakpoints these, setting those that are new or changed and clearing the rest.
     */
    public void setExceptionBreakpoints(List<ExceptionBreakpoint> wantedExceptions) {
        synchronized (lock) {
            try {
                for (var each : List.copyOf(exceptions)) {
                    if (!wantedExceptions.contains(each)) {
                        removeException(each);
                    }
                }
                for (var each : wantedExceptions) {
                    if (!exceptions.contains(each)) {
                        installException(each);
                    }
                }
            } catch (VMDisconnectedException _) {
                // The program is gone: nothing to set.
            }
        }
    }

    /**
     * The class file version of a class the program has loaded, by its binary name, as the feature release that made it;
     * negative when it uses that release's preview features, and 0 when it is not loaded or that is not told.
     */
    public int releaseOf(String className) {
        for (var type : vm.classesByName(className)) {
            if (vm.canGetClassFileVersion()) {
                var release = type.majorVersion() - JAVA_1_VERSION + 1;
                return (type.minorVersion() == PREVIEW_MINOR_VERSION) ? -release : release;
            }
        }
        return 0;
    }

    /**
     * Puts new code in place of that of the classes given, by binary name, those the program has loaded: all of them or,
     * when the JVM refuses one, none. Methods being run go on with their old code until they are called again. The
     * breakpoints in the classes, which the JVM forgets, are set anew, and a program that is stopped is reported again.
     */
    public Reload reload(Map<String, byte[]> classes) {
        if (!vm.canRedefineClasses()) {
            return new Reload(List.of(), List.of(), "this JVM cannot replace classes");
        }
        var types = new LinkedHashMap<ReferenceType, byte[]>();
        var notLoaded = new ArrayList<String>();
        for (var entry : classes.entrySet()) {
            var loaded = vm.classesByName(entry.getKey());
            loaded.forEach(type -> types.put(type, entry.getValue()));
            if (loaded.isEmpty()) {
                notLoaded.add(entry.getKey());
            }
        }
        if (types.isEmpty()) {
            return new Reload(List.of(), notLoaded, null);
        }
        try {
            vm.redefineClasses(types);
        } catch (UnsupportedOperationException | LinkageError e) {
            return new Reload(List.of(), notLoaded, whyRefused(types, e));
        }
        synchronized (lock) {
            for (var line : List.copyOf(installed.keySet())) {
                var gone = installed.get(line).stream()
                    .filter(request -> types.containsKey(request.location().declaringType()))
                    .toList();
                vm.eventRequestManager().deleteEventRequests(gone);
                gone.forEach(request -> installed.remove(line, request));
            }
            for (var line : wanted) {
                types.keySet().stream().filter(type -> isOf(type, line)).forEach(type -> addRequests(type, line));
            }
        }
        var thread = stopped;
        if (thread != null) {
            listener.paused(new Pause(thread.uniqueID(), "Reloaded", frames(thread.uniqueID()), threads()));
        }
        return new Reload(types.keySet().stream().map(ReferenceType::name).distinct().toList(), notLoaded, null);
    }

    /**
     * Why the JVM refused the classes, in the words of a Java programmer rather than JDI's.
     */
    private static String whyRefused(Map<ReferenceType, byte[]> types, Throwable refusal) {
        var names = types.keySet().stream().map(ReferenceType::name).distinct().toList();
        var where = " (in " + ((names.size() == 1) ? "" : "one of ") + String.join(", ", names) + ")";
        var message = (refusal.getMessage() == null) ? "" : refusal.getMessage();
        var why = switch (message) {
            case "add method not implemented" -> "a method, constructor or lambda was added, or its parameters or type changed";
            case "delete method not implemented" -> "a method, constructor or lambda was taken away";
            case "schema change not implemented" -> "a field was added, taken away or changed";
            case "hierarchy change not implemented" -> "what it extends or implements changed";
            case "changes to class modifiers not implemented", "changes to method modifiers not implemented" -> "modifiers changed";
            case "class attribute change not implemented" -> "its nested classes, record components or permitted subclasses changed";
            default -> refusal.getClass().getSimpleName() + (message.isEmpty() ? "" : ": " + message);
        };
        return why + where;
    }

    /**
     * Whether the program is stopped.
     */
    public boolean isStopped() {
        return stopped != null;
    }

    /**
     * Lets the program run on.
     */
    public void resume() {
        if (stopped == null) {
            return;
        }
        clearStop();
        // Told first, so that a stop that follows at once is heard after it.
        listener.resumed();
        vm.resume();
    }

    /**
     * Suspends every thread and shows the one most likely of interest: {@code main} when it is alive.
     */
    public void pause() {
        if (stopped != null) {
            return;
        }
        vm.suspend();
        var threads = vm.allThreads();
        var chosen = threads.stream().filter(thread -> thread.name().equals("main")).findFirst().orElse(null);
        if (chosen == null) {
            chosen = threads.stream().filter(this::hasFrames).findFirst().orElse(threads.isEmpty() ? null : threads.getFirst());
        }
        if (chosen == null) {
            vm.resume();
            return;
        }
        stop(chosen, false, "Paused");
    }

    /**
     * Steps a stopped thread: the program runs until the thread reaches another line, and stops again.
     */
    public void step(long threadId, Step how) {
        if (stopped == null) {
            return;
        }
        var thread = thread(threadId);
        var requests = vm.eventRequestManager();
        for (var each : List.copyOf(requests.stepRequests())) {
            if (each.thread().equals(thread)) {
                requests.deleteEventRequest(each);
            }
        }
        var step = requests.createStepRequest(thread, StepRequest.STEP_LINE, how.depth);
        for (var excluded : STEP_EXCLUDES) {
            step.addClassExclusionFilter(excluded);
        }
        step.addCountFilter(1);
        step.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        step.enable();
        resume();
    }

    /**
     * Lets the program run until it reaches a line (or a breakpoint first). Returns false, leaving it stopped, when no
     * loaded class has code on that line.
     */
    public boolean runTo(SourceLine line) {
        if (stopped == null) {
            return false;
        }
        var locations = new ArrayList<Location>();
        for (var type : typesOf(line, vm.allClasses())) {
            locations.addAll(locationsOf(type, line));
        }
        if (locations.isEmpty()) {
            return false;
        }
        synchronized (lock) {
            for (var location : locations) {
                var request = vm.eventRequestManager().createBreakpointRequest(location);
                request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                request.putProperty(RUN_TO, line);
                request.enable();
                runTo.add(request);
            }
        }
        resume();
        return true;
    }

    /**
     * The program's threads, the stopped one first.
     */
    public List<ThreadInfo> threads() {
        var current = stopped;
        var threads = new ArrayList<ThreadInfo>();
        for (var thread : vm.allThreads()) {
            threads.add(new ThreadInfo(thread.uniqueID(), thread.name(), state(thread), thread.isSuspended()));
        }
        var currentId = (current == null) ? -1 : current.uniqueID();
        threads.sort(Comparator.comparing((ThreadInfo each) -> each.id() != currentId).thenComparing(ThreadInfo::name));
        return threads;
    }

    /**
     * A suspended thread's stack, newest frame first; empty when the thread is not suspended.
     */
    public List<Frame> frames(long threadId) {
        var thread = thread(threadId);
        try {
            var frames = new ArrayList<Frame>();
            var stack = thread.frames();
            for (var i = 0; (i < stack.size()) && (i < MAX_FRAMES); i++) {
                frames.add(frame(i, stack.get(i).location()));
            }
            return frames;
        } catch (IncompatibleThreadStateException _) {
            return List.of();
        }
    }

    /**
     * What a frame can see: {@code this}, the method's arguments and the local variables in scope, and the static
     * fields of its class.
     */
    public List<Variable> variables(long threadId, int frameIndex) {
        var thread = thread(threadId);
        var calls = calls(thread);
        var frame = stackFrame(thread, frameIndex);
        var rows = new ArrayList<Variable>();
        var exception = stoppedException;
        if ((exception != null) && (frameIndex == 0) && thread.equals(stopped)) {
            rows.add(Values.variable(EXCEPTION_NAME, exception.referenceType().name(), exception, calls));
        }
        var self = frame.thisObject();
        if (self != null) {
            rows.add(Values.variable("this", self.referenceType().name(), self, calls));
        }
        try {
            var locals = frame.visibleVariables();
            var values = frame.getValues(locals);
            for (var local : locals) {
                rows.add(Values.variable(local.name(), local.typeName(), values.get(local), new Slot.Local(frameIndex, local), calls));
            }
        } catch (AbsentInformationException _) {
            var arguments = frame.getArgumentValues();
            for (var i = 0; i < arguments.size(); i++) {
                var argument = arguments.get(i);
                rows.add(Values.variable("arg" + i, (argument == null) ? "" : argument.type().name(), argument, calls));
            }
            rows.add(Variable.message("", "Local variables are not known: the class was compiled without -g", false));
        }
        // Showing a value may call a method, which leaves the frame's mirror stale.
        var statics = Values.statics(stackFrame(thread, frameIndex).location().declaringType());
        if (statics != null) {
            rows.add(statics);
        }
        return rows;
    }

    /**
     * The rows a variable opens onto: an object's fields, an array's or a collection's elements, a class's statics.
     */
    public List<Variable> children(long threadId, Variable parent) {
        return Values.children(parent, calls(thread(threadId)));
    }

    /**
     * Works out an expression in a frame, as if it were written there. A result that cannot be worked out comes back
     * as an error row saying why. An expression that names a variable, a field or an array element gives a row whose
     * value can be set.
     */
    public Variable evaluate(long threadId, int frameIndex, String expression) {
        var thread = thread(threadId);
        var calls = calls(thread);
        try {
            var located = new Evaluator(thread, frameIndex, calls, extraNames(thread, frameIndex)).locate(expression);
            var value = located.value();
            return Values.variable(expression, (value == null) ? "" : value.type().name(), value, located.slot(), calls);
        } catch (EvaluationException | IllegalArgumentException e) {
            return Variable.message(expression, e.getMessage(), true);
        }
    }

    /**
     * Changes a variable's value to that of an expression worked out in a frame, as {@code total = 42} would there,
     * and returns its row as it is now. Throws, saying why, when the row cannot be changed, the expression cannot be
     * worked out, or its value does not fit the variable's type.
     */
    public Variable setValue(long threadId, int frameIndex, Variable variable, String expression) {
        if (!variable.canSet()) {
            throw new EvaluationException(variable.name() + " cannot be changed");
        }
        var thread = thread(threadId);
        var calls = calls(thread);
        var value = new Evaluator(thread, frameIndex, calls, extraNames(thread, frameIndex)).assign(variable.slot(), expression);
        return Values.variable(variable.name(), variable.type(), value, variable.slot(), calls);
    }

    /**
     * A row shown again, for what changed in its value since, as an array's elements after one was set.
     */
    public Variable refresh(long threadId, Variable variable) {
        if ((variable.value() == null) || variable.error()) {
            return variable;
        }
        var calls = calls(thread(threadId));
        return Values.variable(variable.name(), variable.type(), variable.value(), variable.slot(), calls);
    }

    /**
     * Ends the session without stopping the program: an attached JVM runs on, with its breakpoints cleared.
     */
    public void detach() {
        try {
            vm.dispose();
        } catch (VMDisconnectedException _) {
            // Already gone.
        }
        end();
    }

    /**
     * Whether the session attached to a JVM that was already running, rather than one decaf4j started.
     */
    public boolean isAttached() {
        return attached;
    }

    private void readEvents() {
        var queue = vm.eventQueue();
        try {
            while (true) {
                var events = queue.remove();
                var stops = new ArrayList<Stop>();
                for (var event : events) {
                    switch (event) {
                        case ClassPrepareEvent prepared -> classPrepared(prepared.referenceType());
                        case BreakpointEvent hit when !calling.get() -> {
                            var line = (hit.request().getProperty(LINE) instanceof SourceLine source) ? source.condition() : "";
                            stops.add(new Stop(hit.thread(), breakpointReason(hit), line, null));
                        }
                        case StepEvent step when !calling.get() -> {
                            stops.add(new Stop(step.thread(), "Stepped to " + where(step), "", null));
                        }
                        case ExceptionEvent thrown when !calling.get() -> {
                            var breakpoint = (ExceptionBreakpoint) thrown.request().getProperty(EXCEPTION);
                            var condition = (breakpoint == null) ? "" : breakpoint.condition();
                            stops.add(new Stop(thrown.thread(), exceptionReason(thrown), condition, thrown.exception()));
                        }
                        case VMDeathEvent _ -> {
                            // The program is exiting; the disconnect follows.
                        }
                        case VMDisconnectEvent _ -> {
                            end();
                            return;
                        }
                        default -> {
                            // Other events are not asked for, or arrive during a method call the user made: let them go.
                        }
                    }
                }
                var always = stops.stream().filter(each -> each.condition().isEmpty()).findFirst().orElse(null);
                if (stops.isEmpty()) {
                    events.resume();
                } else if (always != null) {
                    stop(always.thread(), true, always.reason(), always.exception());
                } else {
                    var conditional = List.copyOf(stops);
                    Thread.ofVirtual().name("debug-condition").start(() -> decide(events, conditional));
                }
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } catch (VMDisconnectedException _) {
            end();
        }
    }

    /**
     * Works out the conditions of breakpoints the program reached, and stops at the first that holds, or that cannot be
     * worked out (saying why in the console); when none holds, lets the program run on. Runs off the event thread,
     * which meanwhile lets go of events from methods the conditions call.
     */
    private void decide(EventSet events, List<Stop> stops) {
        try {
            for (var each : stops) {
                String reason;
                try {
                    if (!holds(each.thread(), each.condition(), each.exception())) {
                        continue;
                    }
                    reason = each.reason();
                } catch (RuntimeException e) {
                    if (e instanceof VMDisconnectedException) {
                        throw e;
                    }
                    var why = (e.getMessage() == null) ? e.getClass().getSimpleName() : e.getMessage();
                    reason = each.reason() + ": the condition " + each.condition() + " failed: " + why;
                    listener.message(reason + "\n");
                }
                if (stopped == null) {
                    stop(each.thread(), true, reason, each.exception());
                } else {
                    // Paused meanwhile, which suspended every thread again: the breakpoint's suspension can go.
                    events.resume();
                }
                return;
            }
            events.resume();
        } catch (VMDisconnectedException _) {
            end();
        }
    }

    /**
     * Whether a condition is true in the top frame of a thread stopped by an event. Throws, saying why, when it cannot
     * be worked out or is not a boolean.
     */
    private boolean holds(ThreadReference thread, String condition, ObjectReference exception) {
        var calls = new Invocations(vm, thread, calling);
        var names = (exception == null) ? Map.<String, Value>of() : Map.<String, Value>of(EXCEPTION_NAME, exception);
        var value = new Evaluator(thread, 0, calls, names).locate(condition).value();
        var unboxed = (value instanceof ObjectReference object) ? Invocations.unbox(object) : value;
        if (unboxed instanceof BooleanValue bool) {
            return bool.value();
        }
        throw new EvaluationException("it is not a boolean but " + Values.text(value, calls));
    }

    /**
     * The program stopped in a thread: forgets the steps and run-to-line breakpoints that were waiting, and reports
     * where.
     */
    private void stop(ThreadReference thread, boolean byEvent, String reason) {
        stop(thread, byEvent, reason, null);
    }

    private void stop(ThreadReference thread, boolean byEvent, String reason, ObjectReference exception) {
        var requests = vm.eventRequestManager();
        requests.deleteEventRequests(List.copyOf(requests.stepRequests()));
        synchronized (lock) {
            requests.deleteEventRequests(runTo);
            runTo.clear();
        }
        stopped = thread;
        stoppedByEvent = byEvent;
        stoppedException = exception;
        listener.paused(new Pause(thread.uniqueID(), reason, frames(thread.uniqueID()), threads()));
    }

    private void clearStop() {
        stopped = null;
        stoppedByEvent = false;
        stoppedException = null;
    }

    private String breakpointReason(BreakpointEvent hit) {
        var line = hit.request().getProperty(LINE);
        if (line != null) {
            return "Breakpoint at " + line;
        }
        return "Reached " + where(hit);
    }

    /**
     * Why an exception breakpoint stopped: the exception's class and message, where it was thrown, and whether the
     * program catches it.
     */
    private static String exceptionReason(ExceptionEvent thrown) {
        var exception = thrown.exception();
        var text = new StringBuilder(exception.referenceType().name());
        var messageField = exception.referenceType().fieldByName("detailMessage");
        if ((messageField != null) && (exception.getValue(messageField) instanceof StringReference message)) {
            var value = message.value();
            text.append(": ").append((value.length() > MAX_MESSAGE) ? value.substring(0, MAX_MESSAGE) + "…" : value);
        }
        var caught = (thrown.catchLocation() == null) ? "uncaught" : "caught";
        return "Exception " + text + " at " + where(thrown) + " (" + caught + ")";
    }

    private static String where(LocatableEvent event) {
        var location = event.location();
        try {
            return location.sourceName() + ":" + location.lineNumber();
        } catch (AbsentInformationException _) {
            return location.declaringType().name() + "." + location.method().name();
        }
    }

    private void end() {
        if (ended.compareAndSet(false, true)) {
            clearStop();
            if (listener != null) {
                listener.ended();
            }
        }
    }

    /**
     * Sets a breakpoint in the classes of its file that are loaded, and asks to hear when others load.
     */
    private void install(SourceLine line, List<ReferenceType> loaded) {
        var path = line.sourcePath();
        if (!preparing.containsKey(path)) {
            var request = vm.eventRequestManager().createClassPrepareRequest();
            request.addSourceNameFilter(line.fileName());
            if (!line.packageName().isEmpty()) {
                request.addClassFilter(line.packageName() + ".*");
            }
            request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            request.enable();
            preparing.put(path, request);
        }
        for (var type : typesOf(line, loaded)) {
            addRequests(type, line);
        }
    }

    private void remove(SourceLine line) {
        wanted.remove(line);
        var requests = installed.removeAll(line);
        if (!requests.isEmpty()) {
            vm.eventRequestManager().deleteEventRequests(requests);
        }
        var path = line.sourcePath();
        var stillWanted = wanted.stream().anyMatch(each -> each.sourcePath().equals(path));
        if (!stillWanted) {
            var request = preparing.remove(path);
            if (request != null) {
                vm.eventRequestManager().deleteEventRequest(request);
            }
        }
    }

    private void classPrepared(ReferenceType type) {
        synchronized (lock) {
            for (var line : wanted) {
                if (isOf(type, line)) {
                    addRequests(type, line);
                }
            }
            for (var each : exceptions) {
                if (each.className().equals(type.name())) {
                    addExceptionRequest(type, each);
                }
            }
        }
    }

    /**
     * Sets an exception breakpoint on its class wherever it is loaded, and asks to hear when it loads again (into
     * another class loader, or for the first time).
     */
    private void installException(ExceptionBreakpoint breakpoint) {
        exceptions.add(breakpoint);
        var name = breakpoint.className();
        if (!exceptionPreparing.containsKey(name)) {
            var request = vm.eventRequestManager().createClassPrepareRequest();
            request.addClassFilter(name);
            request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            request.enable();
            exceptionPreparing.put(name, request);
        }
        for (var type : vm.classesByName(name)) {
            addExceptionRequest(type, breakpoint);
        }
    }

    private void removeException(ExceptionBreakpoint breakpoint) {
        exceptions.remove(breakpoint);
        var name = breakpoint.className();
        var requests = exceptionRequests.removeAll(name);
        if (!requests.isEmpty()) {
            vm.eventRequestManager().deleteEventRequests(requests);
        }
        var stillWanted = exceptions.stream().anyMatch(each -> each.className().equals(name));
        var preparing = stillWanted ? null : exceptionPreparing.remove(name);
        if (preparing != null) {
            vm.eventRequestManager().deleteEventRequest(preparing);
        }
    }

    private void addExceptionRequest(ReferenceType type, ExceptionBreakpoint breakpoint) {
        var requests = exceptionRequests.get(breakpoint.className());
        if (requests.stream().anyMatch(request -> request.exception().equals(type))) {
            return;
        }
        var request = vm.eventRequestManager().createExceptionRequest(type, breakpoint.caught(), breakpoint.uncaught());
        request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        request.putProperty(EXCEPTION, breakpoint);
        request.enable();
        exceptionRequests.put(breakpoint.className(), request);
    }

    private void addRequests(ReferenceType type, SourceLine line) {
        var requests = installed.get(line);
        for (var location : locationsOf(type, line)) {
            var exists = requests.stream().anyMatch(request -> request.location().equals(location));
            if (!exists) {
                var request = vm.eventRequestManager().createBreakpointRequest(location);
                request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                request.putProperty(LINE, line);
                request.enable();
                installed.put(line, request);
            }
        }
    }

    private static List<Location> locationsOf(ReferenceType type, SourceLine line) {
        try {
            return type.locationsOfLine(line.line());
        } catch (AbsentInformationException _) {
            return List.of();
        }
    }

    /**
     * The loaded classes compiled from a breakpoint's file: in its package, with its source file name.
     */
    private static List<ReferenceType> typesOf(SourceLine line, List<ReferenceType> loaded) {
        var prefix = line.packageName().isEmpty() ? "" : line.packageName() + ".";
        var types = new ArrayList<ReferenceType>();
        for (var type : loaded) {
            var name = type.name();
            if (name.startsWith(prefix) && (name.indexOf('.', prefix.length()) < 0) && isOf(type, line)) {
                types.add(type);
            }
        }
        return types;
    }

    private static boolean isOf(ReferenceType type, SourceLine line) {
        var name = type.name();
        var packageName = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : "";
        if (!packageName.equals(line.packageName())) {
            return false;
        }
        try {
            return type.sourceName().equals(line.fileName());
        } catch (AbsentInformationException _) {
            return false;
        }
    }

    /**
     * The names an expression in a frame may use besides the frame's own: {@code exception} in the top frame of the
     * thread an exception breakpoint stopped.
     */
    private Map<String, Value> extraNames(ThreadReference thread, int frameIndex) {
        var exception = stoppedException;
        if ((exception == null) || (frameIndex != 0) || !thread.equals(stopped)) {
            return Map.of();
        }
        return Map.of(EXCEPTION_NAME, exception);
    }

    private Invocations calls(ThreadReference thread) {
        var canCall = stoppedByEvent && thread.equals(stopped);
        return new Invocations(vm, canCall ? thread : null, calling);
    }

    private ThreadReference thread(long threadId) {
        for (var thread : vm.allThreads()) {
            if (thread.uniqueID() == threadId) {
                return thread;
            }
        }
        throw new EvaluationException("The thread has ended");
    }

    private static StackFrame stackFrame(ThreadReference thread, int index) {
        try {
            return thread.frame(index);
        } catch (IncompatibleThreadStateException | IndexOutOfBoundsException e) {
            throw new EvaluationException("The thread is no longer suspended there", e);
        }
    }

    private boolean hasFrames(ThreadReference thread) {
        try {
            return thread.frameCount() > 0;
        } catch (IncompatibleThreadStateException _) {
            return false;
        }
    }

    private static Frame frame(int index, Location location) {
        String sourcePath;
        try {
            sourcePath = location.sourcePath();
        } catch (AbsentInformationException _) {
            sourcePath = null;
        }
        // A method that runs its old code after its class was reloaded has no name of its own left.
        var name = location.method().isObsolete() ? "(old code)" : location.method().name();
        return new Frame(index, location.declaringType().name(), name, sourcePath, location.lineNumber());
    }

    private static String state(ThreadReference thread) {
        return switch (thread.status()) {
            case ThreadReference.THREAD_STATUS_RUNNING -> "RUNNING";
            case ThreadReference.THREAD_STATUS_SLEEPING -> "SLEEPING";
            case ThreadReference.THREAD_STATUS_MONITOR -> "MONITOR";
            case ThreadReference.THREAD_STATUS_WAIT -> "WAIT";
            case ThreadReference.THREAD_STATUS_NOT_STARTED -> "NOT STARTED";
            case ThreadReference.THREAD_STATUS_ZOMBIE -> "FINISHED";
            default -> "UNKNOWN";
        };
    }
}
