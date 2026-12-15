package decaf4j.terminal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/**
 * A program running in a terminal: its {@link Pty} and the {@link Terminal} its output is shown in, joined by threads
 * of their own. One thread reads what the program writes into a queue, one writes what is typed and the terminal's
 * answers to the program, and one waits for it to end. The terminal itself is used on one thread only, the one that
 * calls {@link #pump} (in decaf4j, the event thread), when {@code wake} says there is output.
 *
 * <p>The threads are platform threads: they spend their lives blocked in native calls, which would pin a virtual
 * thread's carrier. The queue of output is bounded, so a program that writes faster than it is shown waits, as it
 * would for a terminal window.
 *
 * <p>Not a value class: it stands for one running program.
 */
public final class Session {

    private static final byte[] END = new byte[0];

    private final Pty pty;
    private final Terminal terminal;
    private final BlockingQueue<byte[]> output = new ArrayBlockingQueue<>(256);
    private final BlockingQueue<byte[]> input = new LinkedBlockingQueue<>();
    private final Runnable wake;
    private volatile Integer exitCode;
    private volatile boolean ended;

    private Session(Pty pty, int columns, int rows, int scrollback, Runnable wake) {
        this.pty = pty;
        this.wake = wake;
        terminal = new Terminal(columns, rows, scrollback, this::send);
    }

    /**
     * Starts {@code command} in {@code folder} with {@code environment}, in a terminal of {@code columns} by
     * {@code rows} keeping {@code scrollback} lines. {@code wake} is called, on another thread, when there is output to
     * {@link #pump} or the program has ended; {@code exited} gets the exit code, on another thread, once the program
     * has ended and its last output has been read.
     */
    public static Session start(List<String> command,
                                Path folder,
                                Map<String, String> environment,
                                int columns,
                                int rows,
                                int scrollback,
                                Runnable wake,
                                IntConsumer exited) throws IOException {
        var pty = Pty.start(command, folder, environment, columns, rows);
        var session = new Session(pty, columns, rows, scrollback, wake);
        var name = "terminal " + pty.pid();
        var reader = Thread.ofPlatform().daemon().name(name + " reader").unstarted(session::read);
        var writer = Thread.ofPlatform().daemon().name(name + " writer").unstarted(session::write);
        Thread.ofPlatform().daemon().name(name + " waiter").start(() -> {
            int code;
            try {
                code = pty.waitFor();
            } catch (IOException _) {
                code = -1;
            }
            session.exitCode = code;
            try {
                reader.join(TimeUnit.SECONDS.toMillis(2));
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
            exited.accept(code);
        });
        reader.start();
        writer.start();
        return session;
    }

    public Terminal terminal() {
        return terminal;
    }

    public int pid() {
        return pty.pid();
    }

    /**
     * The process group in the foreground of the terminal: {@link #pid} when the shell waits at its prompt, another when
     * it runs a program; -1 when it cannot be told.
     */
    public int foregroundGroup() {
        return pty.foregroundGroup();
    }

    /**
     * The program's exit code once it has ended, else null.
     */
    public Integer exitCode() {
        return exitCode;
    }

    /**
     * Whether the program's output has ended and all of it has been pumped into the terminal.
     */
    public boolean isEnded() {
        return ended && output.isEmpty();
    }

    /**
     * Feeds the terminal what the program wrote, up to about {@code maxBytes}; returns whether more is waiting. Called on
     * the terminal's thread only.
     */
    public boolean pump(int maxBytes) {
        var fed = 0;
        while (fed < maxBytes) {
            var chunk = output.poll();
            if (chunk == null) {
                return false;
            }
            if (chunk == END) {
                ended = true;
                return false;
            }
            terminal.feed(chunk, 0, chunk.length);
            fed += chunk.length;
        }
        return !output.isEmpty();
    }

    /**
     * Sends text to the program, as typed.
     */
    public void send(String text) {
        send(text.getBytes(StandardCharsets.UTF_8));
    }

    public void send(byte[] bytes) {
        if (!ended && (bytes.length > 0)) {
            input.add(bytes);
        }
    }

    /**
     * Makes the terminal {@code columns} by {@code rows} and tells the program. Called on the terminal's thread only.
     */
    public void resize(int columns, int rows) {
        if ((columns == terminal.columns()) && (rows == terminal.rows())) {
            return;
        }
        terminal.resize(columns, rows);
        pty.resize(columns, rows);
    }

    /**
     * Ends the program as closing a terminal window does: a hang-up, then, if it is still running a moment later, a kill.
     */
    public void close() {
        pty.hangUp();
        Thread.ofPlatform().daemon().name("terminal " + pty.pid() + " closer").start(() -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException _) {
                return;
            }
            if (exitCode == null) {
                pty.kill();
            }
        });
        input.add(END);
    }

    private void read() {
        var buffer = new byte[64 * 1024];
        try {
            while (true) {
                var count = pty.read(buffer);
                if (count < 0) {
                    break;
                }
                output.put(Arrays.copyOf(buffer, count));
                wake.run();
            }
        } catch (IOException _) {
            // The terminal has gone.
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } finally {
            // Only this thread closes the terminal, so it is never closed under a read that is still waiting.
            pty.close();
            input.add(END);
            try {
                output.put(END);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
            wake.run();
        }
    }

    private void write() {
        try {
            while (true) {
                var bytes = input.take();
                if (bytes == END) {
                    break;
                }
                try {
                    pty.write(bytes);
                } catch (IOException _) {
                    break;
                }
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }
}
