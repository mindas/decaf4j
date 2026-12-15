package decaf4j.mcp;

import decaf4j.models.JsonData;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * {@code decaf4j --mcp}: the MCP server an agent such as Claude Code starts over stdio, which passes what the agent
 * sends to the decaf4j whose terminal the agent runs in, and back, after saying who calls ({@link McpServer}'s hello).
 * The decaf4j is the one {@link McpServer#SOCKET_VARIABLE} names; when the agent did not pass that on, it is the one,
 * among the sockets in {@link McpServer#folder()}, that knows a process the bridge descends from, else the first that
 * answers. Nothing but MCP is written to stdout; what goes wrong goes to stderr.
 */
public final class McpBridge {

    private McpBridge() {
    }

    public static void main(String[] args) {
        var processes = new ArrayList<Long>();
        var process = ProcessHandle.current();
        while (process != null) {
            processes.add(process.pid());
            process = process.parent().orElse(null);
        }
        try {
            var exit = run(System.in, new FileOutputStream(FileDescriptor.out), System.getenv(), processes, McpServer.folder());
            System.exit(exit);
        } catch (IOException e) {
            System.err.println("decaf4j --mcp: " + e.getMessage());
            System.exit(1);
        }
    }

    /**
     * Joins {@code in} and {@code out} to a decaf4j, found as the class says, for a bridge whose environment is
     * {@code environment} and whose process and its ancestors are {@code processes}; returns when either side ends,
     * with the exit status: 0, or 1 when no decaf4j could be reached.
     */
    public static int run(InputStream in,
                          OutputStream out,
                          Map<String, String> environment,
                          List<Long> processes,
                          Path folder) throws IOException {
        var terminal = environment.getOrDefault(McpServer.TERMINAL_VARIABLE, "");
        var named = environment.get(McpServer.SOCKET_VARIABLE);
        var candidates = new ArrayList<Path>();
        if ((named != null) && !named.isBlank()) {
            candidates.add(Path.of(named));
        } else if (Files.isDirectory(folder)) {
            try (var sockets = Files.list(folder)) {
                sockets.filter(each -> each.getFileName().toString().endsWith(".sock"))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(candidates::add);
            }
        }
        Joined fallback = null;
        for (var socket : candidates) {
            var joined = join(socket, terminal, processes);
            if (joined == null) {
                continue;
            }
            if (joined.known()) {
                if (fallback != null) {
                    fallback.channel().close();
                }
                return pipe(in, out, joined.channel());
            }
            if (fallback == null) {
                fallback = joined;
            } else {
                joined.channel().close();
            }
        }
        if (fallback == null) {
            System.err.println("decaf4j --mcp: no decaf4j is running; start one and run the agent in its terminal");
            return 1;
        }
        return pipe(in, out, fallback.channel());
    }

    /**
     * A connection to a decaf4j, and whether it knows the caller.
     */
    private value record Joined(SocketChannel channel, boolean known) {
    }

    private static Joined join(Path socket, String terminal, List<Long> processes) {
        try {
            var channel = SocketChannel.open(StandardProtocolFamily.UNIX);
            try {
                channel.connect(UnixDomainSocketAddress.of(socket));
                var pids = new ArrayList<JsonValue>();
                for (var pid : processes) {
                    pids.add(JsonNumber.of(pid));
                }
                var hello = JsonData.object(Map.of(
                    "decaf4j", JsonString.of("hello"),
                    "terminal", JsonString.of(terminal),
                    "processes", JsonArray.of(pids)
                ));
                var output = Channels.newOutputStream(channel);
                output.write((JsonData.compact(hello) + "\n").getBytes(StandardCharsets.UTF_8));
                output.flush();
                var welcome = JsonData.parse(readLine(Channels.newInputStream(channel)));
                return new Joined(channel, JsonData.bool(welcome, "known", false));
            } catch (IOException | RuntimeException e) {
                channel.close();
                return null;
            }
        } catch (IOException _) {
            return null;
        }
    }

    /**
     * Reads a line a byte at a time, so nothing after it is taken from the stream.
     */
    private static String readLine(InputStream in) throws IOException {
        var line = new ByteArrayOutputStream();
        int b;
        while (((b = in.read()) >= 0) && (b != '\n')) {
            line.write(b);
        }
        if ((b < 0) && (line.size() == 0)) {
            throw new IOException("the connection closed");
        }
        return line.toString(StandardCharsets.UTF_8);
    }

    private static int pipe(InputStream in, OutputStream out, SocketChannel channel) throws IOException {
        try (channel) {
            var toDecaf4j = Thread.ofVirtual().name("mcp-in").start(() -> {
                try {
                    copy(in, Channels.newOutputStream(channel));
                } catch (IOException _) {
                    // decaf4j went away; the other side notices.
                }
                try {
                    channel.shutdownOutput();
                } catch (IOException _) {
                    // Closed already.
                }
            });
            try {
                copy(Channels.newInputStream(channel), out);
            } catch (IOException _) {
                // The agent went away, or decaf4j did.
            }
            toDecaf4j.interrupt();
            return 0;
        }
    }

    private static void copy(InputStream from, OutputStream to) throws IOException {
        var buffer = new byte[8192];
        int read;
        while ((read = from.read(buffer)) >= 0) {
            to.write(buffer, 0, read);
            to.flush();
        }
    }

    /**
     * Writes the script an agent is told to start as decaf4j's MCP server: this JVM's java, with the flags and class
     * path decaf4j runs with, starting the bridge. Rewritten each time decaf4j starts, at the same place, so the agent's
     * configuration need not change when decaf4j moves to another JDK.
     */
    public static void writeLauncher(Path script) throws IOException {
        var java = ProcessHandle.current().info().command().orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        var text = """
            #!/bin/sh
            # Written by decaf4j each time it starts: decaf4j's MCP server, for agents in its terminals (claude mcp add).
            exec %s -XX:TieredStopAtLevel=1 -XX:+UseSerialGC --enable-preview --add-modules jdk.incubator.json \\
                -cp %s decaf4j.Main --mcp "$@"
            """.formatted(quoted(java), quoted(System.getProperty("java.class.path")));
        Files.createDirectories(script.getParent());
        var temporary = Files.createTempFile(script.getParent(), script.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, text);
            try {
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rwx------"));
            } catch (UnsupportedOperationException _) {
                // Not a POSIX file system.
            }
            Files.move(temporary, script, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * A word quoted for a POSIX shell.
     */
    static String quoted(String word) {
        return "'" + word.replace("'", "'\\''") + "'";
    }
}
