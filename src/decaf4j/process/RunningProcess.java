package decaf4j.process;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.TimeUnit;

/**
 * A program started without a shell that runs for as long as it likes, such as one the user runs from the IDE: its
 * output is handed over as it is printed, text can be typed into its stdin, and it can be stopped. Identity matters
 * here, so this is not a value class: each instance stands for one live process.
 */
public final class RunningProcess {

    /**
     * Hears what the program prints and how it ends, on a background thread. Output comes in pieces as the program
     * prints them, not in lines, so a prompt without a line break shows at once.
     */
    public interface Listener {
        void output(String text, boolean error);

        void exited(int exitCode);
    }

    private static final long STOP_GRACE_MILLIS = 2000;

    private final Process process;
    private final OutputStream stdin;
    private volatile boolean stopped;

    private RunningProcess(Process process) {
        this.process = process;
        this.stdin = process.getOutputStream();
    }

    /**
     * Starts {@code command} in {@code directory} with extra environment variables; {@code listener} hears its output
     * and, last, its exit code. Throws when the program cannot start.
     */
    public static RunningProcess start(List<String> command, Path directory, Map<String, String> environment, Listener listener)
        throws IOException {
        var builder = new ProcessBuilder(command);
        if (directory != null) {
            builder.directory(directory.toFile());
        }
        builder.environment().putAll(environment);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IOException("Cannot run " + command.getFirst() + ": " + e.getMessage(), e);
        }
        CpuUse.watch(process, command.getFirst());
        var running = new RunningProcess(process);
        Thread.ofVirtual().name("run-" + process.pid()).start(() -> running.supervise(listener));
        return running;
    }

    /**
     * Reads stdout and stderr at the same time, each in a subtask, until the program closes them, then reports how
     * it ended. Stopping the program closes both pipes, which ends the subtasks.
     */
    private void supervise(Listener listener) {
        try (var scope = StructuredTaskScope.<Void>open()) {
            scope.fork(() -> pump(process.getInputStream(), listener, false));
            scope.fork(() -> pump(process.getErrorStream(), listener, true));
            scope.join();
        } catch (ExecutionException e) {
            listener.output("Cannot read the program's output: " + e.getCause().getMessage() + "\n", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            listener.exited(process.waitFor());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            listener.exited(-1);
        }
    }

    private static Void pump(InputStream stream, Listener listener, boolean error) throws IOException {
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            var buffer = new char[8192];
            for (var count = reader.read(buffer); count >= 0; count = reader.read(buffer)) {
                if (count > 0) {
                    listener.output(new String(buffer, 0, count), error);
                }
            }
        }
        return null;
    }

    /**
     * Types text into the program's stdin. Throws when the program no longer reads it.
     */
    public void write(String text) throws IOException {
        stdin.write(text.getBytes(StandardCharsets.UTF_8));
        stdin.flush();
    }

    /**
     * Closes the program's stdin, as Ctrl+D does in a terminal.
     */
    public void closeInput() throws IOException {
        stdin.close();
    }

    /**
     * Asks the program and its children to stop, and kills whatever is still running a moment later.
     */
    public void stop() {
        stopped = true;
        var children = process.descendants().toList();
        process.destroy();
        children.forEach(ProcessHandle::destroy);
        Thread.ofVirtual().name("stop-" + process.pid()).start(() -> {
            try {
                if (!process.waitFor(STOP_GRACE_MILLIS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException _) {
                process.destroyForcibly();
            }
            children.forEach(ProcessHandle::destroyForcibly);
        });
    }

    /**
     * Tells whether {@link #stop} was called.
     */
    public boolean wasStopped() {
        return stopped;
    }

    public boolean isAlive() {
        return process.isAlive();
    }
}
