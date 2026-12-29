package decaf4j.testrunner;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells decaf4j how the tests go: a JSON object a line, over the socket it listens on. What the tests print goes the same
 * way, each piece with the test that printed it, so the two never get out of step as they would over stdout; once the
 * socket is gone, it goes to the real stdout and stderr.
 */
final class Reporter {

    /**
     * How JUnit's own assertions word a difference, for those that do not carry the values.
     */
    private static final Pattern DIFFERENCE = Pattern.compile("expected:\\s?<(.*)> but was:\\s?<(.*)>", Pattern.DOTALL);

    /**
     * A description of a failure: its text, and the values that differ, or null.
     */
    private static final class Values {

        private final String expected;
        private final String actual;

        private Values(String expected, String actual) {
            this.expected = expected;
            this.actual = actual;
        }
    }

    private final Writer out;
    private final PrintStream realOut = System.out;
    private final PrintStream realErr = System.err;

    /**
     * The test each thread runs; a thread a test starts inherits it.
     */
    private final InheritableThreadLocal<String> current = new InheritableThreadLocal<>();

    /**
     * The tests and containers running, the last started last.
     */
    private final Set<String> running = new LinkedHashSet<>();
    private final Map<String, Long> started = new ConcurrentHashMap<>();
    private boolean broken;
    private int failures;
    private int finished;

    Reporter(OutputStream socket) {
        out = new BufferedWriter(new OutputStreamWriter(socket, StandardCharsets.UTF_8));
    }

    /**
     * Has everything printed through {@code System.out} and {@code System.err} from now on go to decaf4j.
     */
    void takeOutput() throws IOException {
        System.setOut(new PrintStream(new Relay("out", realOut), true, "UTF-8"));
        System.setErr(new PrintStream(new Relay("err", realErr), true, "UTF-8"));
    }

    synchronized void hello(String token, String framework) {
        send("hello", "token", token, "framework", framework);
    }

    /**
     * Sends an event: its name, then names and values of its members; those whose value is null are left out.
     */
    synchronized void send(String event, String... members) {
        if (broken) {
            return;
        }
        StringBuilder line = new StringBuilder("{\"event\":");
        quote(line, event);
        for (int i = 0; i < members.length; i += 2) {
            if (members[i + 1] != null) {
                line.append(',');
                quote(line, members[i]);
                line.append(':');
                quote(line, members[i + 1]);
            }
        }
        try {
            out.write(line.append("}\n").toString());
            out.flush();
        } catch (IOException e) {
            broken = true;
        }
    }

    void started(String id) {
        current.set(id);
        synchronized (this) {
            running.add(id);
        }
        started.put(id, System.nanoTime());
        send("start", "id", id);
    }

    void skipped(String id, String reason) {
        send("skip", "id", id, "reason", reason);
    }

    /**
     * A test or container ended: {@code status} is passed, failed or aborted.
     */
    void finished(String id, String parent, String status, Throwable failure, boolean test) {
        Long from = started.remove(id);
        synchronized (this) {
            running.remove(id);
            if (test) {
                finished++;
            }
            if (status.equals("failed")) {
                failures++;
            }
        }
        current.set(parent);
        String micros = (from == null) ? null : Long.toString((System.nanoTime() - from) / 1000);
        if (failure == null) {
            send("finish", "id", id, "status", status, "micros", micros);
            return;
        }
        Values values = values(failure);
        send(
            "finish",
            "id", id,
            "status", status,
            "micros", micros,
            "message", messageOf(failure),
            "trace", trace(failure),
            "expected", (values == null) ? null : values.expected,
            "actual", (values == null) ? null : values.actual
        );
    }

    synchronized int failures() {
        return failures;
    }

    synchronized int finished() {
        return finished;
    }

    static String trace(Throwable failure) {
        StringWriter text = new StringWriter();
        try {
            failure.printStackTrace(new PrintWriter(text, true));
        } catch (Throwable e) {
            // An exception whose own message fails: its class says something at least.
            return failure.getClass().getName();
        }
        return text.toString();
    }

    private static String messageOf(Throwable failure) {
        try {
            String message = failure.getMessage();
            return (message == null) ? failure.getClass().getName() : message;
        } catch (Throwable e) {
            return failure.getClass().getName();
        }
    }

    /**
     * The values a failed assertion compared, as opentest4j's and JUnit 4's errors carry them, else as the message words
     * them; null when it compared none.
     */
    private static Values values(Throwable failure) {
        String expected = valueOf(failure, "getExpected");
        String actual = valueOf(failure, "getActual");
        if ((expected != null) && (actual != null)) {
            return new Values(expected, actual);
        }
        if (!(failure instanceof AssertionError)) {
            return null;
        }
        Matcher matcher = DIFFERENCE.matcher(messageOf(failure));
        return matcher.find() ? new Values(matcher.group(1), matcher.group(2)) : null;
    }

    private static String valueOf(Throwable failure, String getter) {
        try {
            Object value = failure.getClass().getMethod(getter).invoke(failure);
            if (value == null) {
                return null;
            }
            if (value.getClass().getName().equals("org.opentest4j.ValueWrapper")) {
                return (String) value.getClass().getMethod("getStringRepresentation").invoke(value);
            }
            return value.toString();
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Whose output a thread's is: the test it runs or was started in, or, when that has ended, the one started last.
     */
    private synchronized String owner() {
        String own = current.get();
        if ((own != null) && running.contains(own)) {
            return own;
        }
        String last = null;
        for (String each : running) {
            last = each;
        }
        return last;
    }

    private static void quote(StringBuilder to, String text) {
        to.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c == '"') || (c == '\\')) {
                to.append('\\').append(c);
            } else if ((c < ' ') || (c == ' ') || (c == ' ') || Character.isSurrogate(c)) {
                // A surrogate may stand alone, which UTF-8 cannot carry.
                to.append(String.format("\\u%04x", (int) c));
            } else {
                to.append(c);
            }
        }
        to.append('"');
    }

    /**
     * Takes what is printed, as UTF-8, and sends it on as text; the bytes of a character may come in two pieces.
     */
    private final class Relay extends OutputStream {

        private final String event;
        private final PrintStream real;
        private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE);
        private byte[] left = new byte[0];

        private Relay(String event, PrintStream real) {
            this.event = event;
            this.real = real;
        }

        @Override
        public void write(int b) {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            boolean gone;
            synchronized (Reporter.this) {
                gone = broken;
            }
            if (gone) {
                real.write(bytes, offset, length);
                return;
            }
            ByteBuffer in = ByteBuffer.allocate(left.length + length);
            in.put(left).put(bytes, offset, length);
            // As a Buffer: flip() returns another type since Java 9.
            ((Buffer) in).flip();
            CharBuffer text = CharBuffer.allocate(in.remaining() + 1);
            decoder.decode(in, text, false);
            left = new byte[in.remaining()];
            in.get(left);
            ((Buffer) text).flip();
            if (text.length() > 0) {
                send(event, "id", owner(), "text", text.toString());
            }
        }

        @Override
        public void flush() {
            real.flush();
        }
    }
}
