package decaf4j.testing;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Where the test runner of one run reports to: a port on the loopback address only, which takes the one connection that
 * gives the run's token. Identity class: it holds the socket.
 */
public final class TestLink implements AutoCloseable {

    private static final int POLL_MILLIS = 200;
    private static final int GREETING_MILLIS = 5000;

    private final ServerSocket server;
    private final String token;

    public TestLink() throws IOException {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        server.setSoTimeout(POLL_MILLIS);
        var random = new byte[16];
        new SecureRandom().nextBytes(random);
        token = HexFormat.of().formatHex(random);
    }

    public int port() {
        return server.getLocalPort();
    }

    public String token() {
        return token;
    }

    /**
     * Waits for the runner and passes on what it says until it hangs up; returns at once when {@code alive} turns false
     * before it came.
     */
    public void read(BooleanSupplier alive, Consumer<TestEvent> events) throws IOException {
        while (true) {
            try (var socket = server.accept()) {
                socket.setSoTimeout(GREETING_MILLIS);
                var lines = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                if (!isRunner(lines)) {
                    continue;
                }
                socket.setSoTimeout(0);
                for (var line = lines.readLine(); line != null; line = lines.readLine()) {
                    var event = TestEvent.parse(line);
                    if (event != null) {
                        events.accept(event);
                    }
                }
                return;
            } catch (SocketTimeoutException _) {
                if (!alive.getAsBoolean()) {
                    return;
                }
            }
        }
    }

    private boolean isRunner(BufferedReader lines) throws IOException {
        var greeting = lines.readLine();
        try {
            return (greeting != null) && (TestEvent.parse(greeting) instanceof TestEvent.Hello(var given, _)) && given.equals(token);
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
