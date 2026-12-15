package decaf4j.terminal;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A program running in a pseudo-terminal, so it sees a terminal as it would in a terminal window: it can ask for the
 * window's size, put the terminal in raw mode, and it gets Ctrl+C as a signal. Made with the C library's own calls,
 * through the JDK's foreign function API: {@code posix_openpt} for the terminal, {@code posix_spawnp} to start the
 * program in a session of its own with the terminal as its controlling terminal, {@code ioctl(TIOCSWINSZ)} to tell it
 * the size, and {@code read}, {@code write} and {@code waitpid}. Linux and macOS have these; Windows, which has ConPTY
 * instead, is not supported yet.
 *
 * <p>The JVM needs {@code --enable-native-access=ALL-UNNAMED} for the calls, as decaf4j's scripts give it.
 *
 * <p>Not a value class: it stands for one running program and its terminal.
 */
public final class Pty {

    /**
     * The constants that differ between the systems.
     */
    private value record Os(int noControllingTerminal,
                            int closeOnExec,
                            short spawnNewSession,
                            short spawnCloseOthers,
                            long setWindowSize,
                            int terminalStop,
                            int childEnded) {
    }

    private static final Os LINUX = new Os(0x100, 0x80000, (short) 0x80, (short) 0, 0x5414L, 20, 17);

    private static final Os MAC = new Os(0x20000, 0, (short) 0x400, (short) 0x4000, 0x80087467L, 18, 20);

    private static final int READ_WRITE = 2;
    private static final int EINTR = 4;
    private static final int EAGAIN_LINUX = 11;
    private static final int EAGAIN_MAC = 35;
    private static final short SPAWN_SET_SIGNAL_DEFAULTS = 0x04;
    private static final short SPAWN_SET_SIGNAL_MASK = 0x08;
    private static final int SIGHUP = 1;
    private static final int SIGKILL = 9;

    private final int master;
    private final int pid;
    private final MemorySegment readBuffer;
    private final MemorySegment writeBuffer;
    /**
     * Held to write, resize or close, so the file descriptor is not used once closed.
     */
    private final Object writing = new Object();

    private volatile boolean closed;

    private Pty(int master, int pid) {
        this.master = master;
        this.pid = pid;
        readBuffer = Arena.ofAuto().allocate(64 * 1024);
        writeBuffer = Arena.ofAuto().allocate(16 * 1024);
    }

    /**
     * Whether this system can make pseudo-terminals here.
     */
    public static boolean isSupported() {
        return os() != null;
    }

    /**
     * Starts {@code command} (its program looked for on the PATH) in {@code folder}, with {@code environment} as its
     * whole environment, in a terminal of {@code columns} by {@code rows}.
     */
    public static Pty start(List<String> command,
                            Path folder,
                            Map<String, String> environment,
                            int columns,
                            int rows) throws IOException {
        var os = os();
        if (os == null) {
            throw new IOException("A terminal is not supported on " + System.getProperty("os.name") + " yet");
        }
        if (command.isEmpty()) {
            throw new IllegalArgumentException("No command");
        }
        var libc = Libc.INSTANCE;
        try (var arena = Arena.ofConfined()) {
            var errno = arena.allocate(Libc.CAPTURE);
            var master = (int) libc.posixOpenpt.invokeExact(errno, READ_WRITE | os.noControllingTerminal() | os.closeOnExec());
            if (master < 0) {
                throw new IOException("Cannot open a pseudo-terminal: " + libc.error(Libc.errno(errno)));
            }
            try {
                if (((int) libc.grantpt.invokeExact(master) != 0) || ((int) libc.unlockpt.invokeExact(master) != 0)) {
                    throw new IOException("Cannot set up the pseudo-terminal");
                }
                var name = arena.allocate(256);
                var named = (int) libc.ptsnameR.invokeExact(master, name, 256L);
                if (named != 0) {
                    throw new IOException("Cannot name the pseudo-terminal: " + libc.error(named));
                }
                setSize(arena, master, columns, rows);
                var pid = spawn(arena, os, name, command, folder, environment);
                return new Pty(master, pid);
            } catch (IOException | RuntimeException | Error e) {
                var _ = (int) libc.close.invokeExact(master);
                throw e;
            }
        } catch (IOException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IOException(e);
        }
    }

    private static int spawn(Arena arena,
                             Os os,
                             MemorySegment terminalName,
                             List<String> command,
                             Path folder,
                             Map<String, String> environment) throws Throwable {
        var libc = Libc.INSTANCE;
        // The C library's types are opaque and of different sizes on each system; this is room enough for any.
        var actions = arena.allocate(1024, 16);
        var attributes = arena.allocate(1024, 16);
        check((int) libc.actionsInit.invokeExact(actions), "file actions");
        try {
            check((int) libc.attributesInit.invokeExact(attributes), "spawn attributes");
            try {
                check((int) libc.addOpen.invokeExact(actions, 0, terminalName, READ_WRITE, 0), "opening the terminal");
                check((int) libc.addDup2.invokeExact(actions, 0, 1), "the terminal as output");
                check((int) libc.addDup2.invokeExact(actions, 0, 2), "the terminal as error output");
                if (libc.addChdir == null) {
                    throw new IOException("This C library cannot start a program in another folder");
                }
                check((int) libc.addChdir.invokeExact(actions, arena.allocateFrom(folder.toString())), "the folder");
                if (libc.addCloseFrom != null) {
                    check((int) libc.addCloseFrom.invokeExact(actions, 3), "closing the JVM's files");
                }
                var noSignals = arena.allocate(256, 8);
                check((int) libc.sigemptyset.invokeExact(noSignals), "the signal mask");
                check((int) libc.setSignalMask.invokeExact(attributes, noSignals), "the signal mask");
                var defaults = arena.allocate(256, 8);
                check((int) libc.sigemptyset.invokeExact(defaults), "the signals");
                // SIGHUP, SIGINT, SIGQUIT, SIGPIPE, SIGTERM, SIGTTIN, SIGTTOU, SIGTSTP and SIGCHLD, which the JVM may ignore or
                // handle, are as a program started from a shell has them.
                int[] signals = {1, 2, 3, 13, 15, 21, 22, os.terminalStop(), os.childEnded()};
                for (var signal : signals) {
                    check((int) libc.sigaddset.invokeExact(defaults, signal), "the signals");
                }
                check((int) libc.setSignalDefaults.invokeExact(attributes, defaults), "the signals");
                var flags = (short) (os.spawnNewSession() | SPAWN_SET_SIGNAL_MASK | SPAWN_SET_SIGNAL_DEFAULTS | os.spawnCloseOthers());
                check((int) libc.setFlags.invokeExact(attributes, flags), "the new session");
                var argv = strings(arena, command);
                var envp = strings(arena, environment.entrySet().stream().map(each -> each.getKey() + "=" + each.getValue()).toList());
                var pid = arena.allocate(ValueLayout.JAVA_INT);
                var program = arena.allocateFrom(command.getFirst());
                var failed = (int) libc.spawnp.invokeExact(pid, program, actions, attributes, argv, envp);
                if (failed != 0) {
                    throw new IOException("Cannot start " + command.getFirst() + ": " + libc.error(failed));
                }
                return pid.get(ValueLayout.JAVA_INT, 0);
            } finally {
                var _ = (int) libc.attributesDestroy.invokeExact(attributes);
            }
        } finally {
            var _ = (int) libc.actionsDestroy.invokeExact(actions);
        }
    }

    private static void check(int result, String what) throws IOException {
        if (result != 0) {
            throw new IOException("Cannot set up " + what + " for the terminal's program: " + Libc.INSTANCE.error(result));
        }
    }

    /**
     * A null-terminated array of C strings.
     */
    private static MemorySegment strings(Arena arena, List<String> values) {
        var array = arena.allocate(ValueLayout.ADDRESS, values.size() + 1L);
        for (var i = 0; i < values.size(); i++) {
            array.setAtIndex(ValueLayout.ADDRESS, i, arena.allocateFrom(values.get(i)));
        }
        array.setAtIndex(ValueLayout.ADDRESS, values.size(), MemorySegment.NULL);
        return array;
    }

    private static void setSize(Arena arena, int fd, int columns, int rows) throws Throwable {
        var size = arena.allocate(8, 2);
        size.set(ValueLayout.JAVA_SHORT, 0, (short) Math.clamp(rows, 1, Short.MAX_VALUE));
        size.set(ValueLayout.JAVA_SHORT, 2, (short) Math.clamp(columns, 1, Short.MAX_VALUE));
        var _ = (int) Libc.INSTANCE.ioctl.invokeExact(fd, os().setWindowSize(), size);
    }

    public int pid() {
        return pid;
    }

    /**
     * Reads what the program wrote into {@code buffer}, waiting until there is some; returns how much, or -1 when the
     * terminal has closed, as when the program and everything it started have ended.
     */
    public int read(byte[] buffer) throws IOException {
        if (closed) {
            return -1;
        }
        var libc = Libc.INSTANCE;
        try (var arena = Arena.ofConfined()) {
            var errno = arena.allocate(Libc.CAPTURE);
            while (true) {
                var count = (long) libc.read.invokeExact(errno, master, readBuffer, Math.min(buffer.length, readBuffer.byteSize()));
                if (count > 0) {
                    MemorySegment.copy(readBuffer, ValueLayout.JAVA_BYTE, 0, buffer, 0, (int) count);
                    return (int) count;
                }
                if (count == 0) {
                    return -1;
                }
                var error = Libc.errno(errno);
                if ((error != EINTR) && (error != EAGAIN_LINUX) && (error != EAGAIN_MAC)) {
                    // EIO: every copy of the terminal's other end is closed.
                    return -1;
                }
            }
        } catch (Throwable e) {
            throw new IOException(e);
        }
    }

    /**
     * Writes to the program's input, as typed.
     */
    public void write(byte[] bytes) throws IOException {
        var libc = Libc.INSTANCE;
        synchronized (writing) {
            if (closed) {
                throw new IOException("The terminal is closed");
            }
            try (var arena = Arena.ofConfined()) {
                var errno = arena.allocate(Libc.CAPTURE);
                var offset = 0;
                while (offset < bytes.length) {
                    var length = (int) Math.min(bytes.length - offset, writeBuffer.byteSize());
                    MemorySegment.copy(bytes, offset, writeBuffer, ValueLayout.JAVA_BYTE, 0, length);
                    var written = (long) libc.write.invokeExact(errno, master, writeBuffer, (long) length);
                    if (written < 0) {
                        var error = Libc.errno(errno);
                        if ((error == EINTR) || (error == EAGAIN_LINUX) || (error == EAGAIN_MAC)) {
                            continue;
                        }
                        throw new IOException("Cannot write to the terminal: " + libc.error(error));
                    }
                    offset += (int) written;
                }
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }
    }

    /**
     * Tells the program the terminal is now {@code columns} by {@code rows}; it gets SIGWINCH.
     */
    public void resize(int columns, int rows) {
        synchronized (writing) {
            if (closed) {
                return;
            }
            try (var arena = Arena.ofConfined()) {
                setSize(arena, master, columns, rows);
            } catch (Throwable _) {
                // The program has gone.
            }
        }
    }

    /**
     * The process group in the terminal's foreground: the program a shell is running, or the shell's own (its
     * {@link #pid}) at its prompt; -1 once the terminal is closed or when it cannot be told.
     */
    public int foregroundGroup() {
        synchronized (writing) {
            if (closed) {
                return -1;
            }
            try {
                return (int) Libc.INSTANCE.tcgetpgrp.invokeExact(master);
            } catch (Throwable _) {
                return -1;
            }
        }
    }

    /**
     * Waits for the program to end and returns its exit code, or 128 and the signal's number when a signal ended it.
     */
    public int waitFor() throws IOException {
        var libc = Libc.INSTANCE;
        try (var arena = Arena.ofConfined()) {
            var errno = arena.allocate(Libc.CAPTURE);
            var status = arena.allocate(ValueLayout.JAVA_INT);
            while (true) {
                var done = (int) libc.waitpid.invokeExact(errno, pid, status, 0);
                if (done == pid) {
                    var value = status.get(ValueLayout.JAVA_INT, 0);
                    var signal = value & 0x7F;
                    return (signal == 0) ? ((value >> 8) & 0xFF) : (128 + signal);
                }
                if (Libc.errno(errno) != EINTR) {
                    throw new IOException("Cannot wait for the terminal's program: " + libc.error(Libc.errno(errno)));
                }
            }
        } catch (IOException e) {
            throw e;
        } catch (Throwable e) {
            throw new IOException(e);
        }
    }

    /**
     * Hangs up the terminal: SIGHUP to every process of the program's session, as closing a terminal window does.
     */
    public void hangUp() {
        signalGroup(SIGHUP);
    }

    /**
     * Ends every process of the program's session at once.
     */
    public void kill() {
        signalGroup(SIGKILL);
    }

    private void signalGroup(int signal) {
        try {
            var _ = (int) Libc.INSTANCE.kill.invokeExact(-pid, signal);
        } catch (Throwable _) {
            // Nothing left to signal.
        }
    }

    /**
     * Closes this side of the terminal; reading and writing end. Only the thread that reads should close it, once
     * reading has ended, so the file descriptor is never closed (and its number reused) while a read on it waits;
     * writing and resizing hold the same lock as closing, so they never use it once closed.
     */
    public void close() {
        synchronized (writing) {
            if (closed) {
                return;
            }
            closed = true;
            try {
                var _ = (int) Libc.INSTANCE.close.invokeExact(master);
            } catch (Throwable _) {
                // Closed already.
            }
        }
    }

    private static Os os() {
        var name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.contains("linux")) {
            return LINUX;
        }
        if (name.contains("mac")) {
            return MAC;
        }
        return null;
    }

    /**
     * The C library's functions, looked up when first needed.
     */
    @SuppressWarnings("restricted")
    private static final class Libc {

        static final StructLayout CAPTURE = Linker.Option.captureStateLayout();
        private static final VarHandle ERRNO = CAPTURE.varHandle(MemoryLayout.PathElement.groupElement("errno"));
        static final Libc INSTANCE = new Libc();

        final MethodHandle posixOpenpt;
        final MethodHandle grantpt;
        final MethodHandle unlockpt;
        final MethodHandle ptsnameR;
        final MethodHandle actionsInit;
        final MethodHandle actionsDestroy;
        final MethodHandle addOpen;
        final MethodHandle addDup2;
        final MethodHandle addChdir;
        final MethodHandle addCloseFrom;
        final MethodHandle attributesInit;
        final MethodHandle attributesDestroy;
        final MethodHandle setFlags;
        final MethodHandle setSignalMask;
        final MethodHandle setSignalDefaults;
        final MethodHandle sigemptyset;
        final MethodHandle sigaddset;
        final MethodHandle spawnp;
        final MethodHandle read;
        final MethodHandle write;
        final MethodHandle ioctl;
        final MethodHandle waitpid;
        final MethodHandle kill;
        final MethodHandle tcgetpgrp;
        final MethodHandle close;
        final MethodHandle strerror;

        private Libc() {
            var errno = Linker.Option.captureCallState("errno");
            var integer = ValueLayout.JAVA_INT;
            var address = ValueLayout.ADDRESS;
            var size = ValueLayout.JAVA_LONG;
            posixOpenpt = function("posix_openpt", FunctionDescriptor.of(integer, integer), errno);
            grantpt = function("grantpt", FunctionDescriptor.of(integer, integer));
            unlockpt = function("unlockpt", FunctionDescriptor.of(integer, integer));
            ptsnameR = function("ptsname_r", FunctionDescriptor.of(integer, integer, address, size));
            actionsInit = function("posix_spawn_file_actions_init", FunctionDescriptor.of(integer, address));
            actionsDestroy = function("posix_spawn_file_actions_destroy", FunctionDescriptor.of(integer, address));
            addOpen = function(
                "posix_spawn_file_actions_addopen",
                FunctionDescriptor.of(integer, address, integer, address, integer, integer)
            );
            addDup2 = function("posix_spawn_file_actions_adddup2", FunctionDescriptor.of(integer, address, integer, integer));
            addChdir = optional("posix_spawn_file_actions_addchdir_np", FunctionDescriptor.of(integer, address, address));
            addCloseFrom = optional("posix_spawn_file_actions_addclosefrom_np", FunctionDescriptor.of(integer, address, integer));
            attributesInit = function("posix_spawnattr_init", FunctionDescriptor.of(integer, address));
            attributesDestroy = function("posix_spawnattr_destroy", FunctionDescriptor.of(integer, address));
            setFlags = function("posix_spawnattr_setflags", FunctionDescriptor.of(integer, address, ValueLayout.JAVA_SHORT));
            setSignalMask = function("posix_spawnattr_setsigmask", FunctionDescriptor.of(integer, address, address));
            setSignalDefaults = function("posix_spawnattr_setsigdefault", FunctionDescriptor.of(integer, address, address));
            sigemptyset = function("sigemptyset", FunctionDescriptor.of(integer, address));
            sigaddset = function("sigaddset", FunctionDescriptor.of(integer, address, integer));
            spawnp = function("posix_spawnp", FunctionDescriptor.of(integer, address, address, address, address, address, address));
            read = function("read", FunctionDescriptor.of(size, integer, address, size), errno);
            write = function("write", FunctionDescriptor.of(size, integer, address, size), errno);
            ioctl = function("ioctl", FunctionDescriptor.of(integer, integer, size, address), Linker.Option.firstVariadicArg(2));
            waitpid = function("waitpid", FunctionDescriptor.of(integer, integer, address, integer), errno);
            kill = function("kill", FunctionDescriptor.of(integer, integer, integer));
            tcgetpgrp = function("tcgetpgrp", FunctionDescriptor.of(integer, integer));
            close = function("close", FunctionDescriptor.of(integer, integer));
            strerror = function("strerror", FunctionDescriptor.of(address, integer));
        }

        private static MethodHandle function(String name, FunctionDescriptor descriptor, Linker.Option... options) {
            var linker = Linker.nativeLinker();
            var symbol = linker.defaultLookup()
                .find(name)
                .orElseThrow(() -> new UnsupportedOperationException("The C library has no " + name));
            return linker.downcallHandle(symbol, descriptor, options);
        }

        private static MethodHandle optional(String name, FunctionDescriptor descriptor) {
            var linker = Linker.nativeLinker();
            return linker.defaultLookup().find(name).map(symbol -> linker.downcallHandle(symbol, descriptor)).orElse(null);
        }

        static int errno(MemorySegment state) {
            return (int) ERRNO.get(state, 0L);
        }

        /**
         * The C library's message for an error number.
         */
        String error(int number) {
            try {
                var message = (MemorySegment) strerror.invokeExact(number);
                return message.reinterpret(1024).getString(0);
            } catch (Throwable _) {
                return "error " + number;
            }
        }
    }

    /**
     * The command a terminal runs by default: the user's login shell, as an interactive login shell for the shells
     * that take those options, as a terminal window starts it.
     */
    public static List<String> defaultShell(Map<String, String> environment) {
        var shell = environment.getOrDefault("SHELL", "");
        if (shell.isBlank()) {
            shell = "/bin/sh";
        }
        var command = new ArrayList<String>();
        command.add(shell);
        var name = Path.of(shell).getFileName().toString();
        if (List.of("bash", "zsh", "fish").contains(name)) {
            command.add("-l");
        }
        command.add("-i");
        return List.copyOf(command);
    }

    /**
     * The command that runs {@code line} as the user's shell would run it typed at its prompt: the default shell, as
     * {@link #defaultShell} starts it, with {@code -c}, so the PATH and aliases its startup files set apply.
     */
    public static List<String> shellCommand(Map<String, String> environment, String line) {
        var command = new ArrayList<>(defaultShell(environment));
        command.add("-c");
        command.add(line);
        return List.copyOf(command);
    }
}
