package decaf4j.mcp;

import decaf4j.models.JsonData;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNull;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * decaf4j's Model Context Protocol server, through which an agent running in one of decaf4j's terminals (Claude Code,
 * or any MCP client) drives decaf4j: its tools are those a {@link Host} gives the caller. It listens on a Unix domain
 * socket in a folder only the user can open, so nothing else on the machine can connect; {@link McpBridge} joins an
 * agent's stdio to it.
 *
 * <p>Each connection starts with a line of decaf4j's own, the bridge's hello, naming the terminal it was started from
 * ({@link #TERMINAL_VARIABLE}) and its process and the processes it descends from, which the server answers with a
 * welcome saying whether the host knows the caller. Then it is MCP: JSON-RPC 2.0 messages, one a line, as over stdio.
 * Tool calls are answered on virtual threads of their own, so a tool that waits (for an agent to finish) holds up
 * nothing else; other requests are answered in turn, so initialize is answered before anything sent after it.
 */
public final class McpServer implements AutoCloseable {

    /**
     * The variable decaf4j's terminals have, naming the socket of the decaf4j they belong to.
     */
    public static final String SOCKET_VARIABLE = "DECAF4J_SOCKET";

    /**
     * The variable decaf4j's terminals have, naming the terminal, so a call says which terminal it comes from.
     */
    public static final String TERMINAL_VARIABLE = "DECAF4J_TERMINAL";

    /**
     * The MCP revisions answered, newest first; a client asking for another gets the newest.
     */
    static final List<String> PROTOCOLS = List.of("2025-06-18", "2025-03-26", "2024-11-05");

    /**
     * Who calls: the terminal its bridge says it was started from ("" when it does not say), and the processes from
     * the bridge's up through its ancestors, which a terminal's program is among when the terminal is not named.
     */
    public value record Caller(String terminal, List<Long> processes) {

        public Caller {
            terminal = (terminal == null) ? "" : terminal;
            processes = List.copyOf(processes);
        }
    }

    /**
     * A tool: its name, a title and a description for the agent, the JSON schema of its arguments, whether it only
     * reads, and what it does.
     */
    public value record Tool(String name, String title, String description, JsonObject schema, boolean readOnly, Handler handler) {
    }

    /**
     * What a tool does with its arguments, answering in text; it throws {@link ToolException} to refuse or fail, saying
     * why.
     */
    @FunctionalInterface
    public interface Handler {
        String call(Caller caller, JsonValue arguments) throws ToolException;
    }

    /**
     * A tool refusing or failing; its message is what the agent is told.
     */
    public static final class ToolException extends Exception {

        public ToolException(String message) {
            super(message);
        }
    }

    /**
     * What the server serves: whether a caller is known (comes from one of the host's terminals), the tools a caller
     * may use, and what the agent is told of them when it connects.
     */
    public interface Host {

        boolean knows(Caller caller);

        List<Tool> tools(Caller caller);

        String instructions(Caller caller);
    }

    private final Path socket;
    private final Host host;
    private final ServerSocketChannel server;
    private volatile boolean closed;

    private McpServer(Path socket, Host host, ServerSocketChannel server) {
        this.socket = socket;
        this.host = host;
        this.server = server;
    }

    /**
     * The folder decaf4j's sockets are in: the {@code decaf4j.runtime} system property's, else {@code decaf4j} in
     * {@code XDG_RUNTIME_DIR}, else a folder of the user's in the temporary folder.
     */
    public static Path folder() {
        var property = System.getProperty("decaf4j.runtime");
        if ((property != null) && !property.isBlank()) {
            return Path.of(property);
        }
        var runtime = System.getenv("XDG_RUNTIME_DIR");
        if ((runtime != null) && !runtime.isBlank()) {
            return Path.of(runtime, "decaf4j");
        }
        return Path.of(System.getProperty("java.io.tmpdir"), "decaf4j-" + System.getProperty("user.name"));
    }

    /**
     * Starts serving {@code host} on a socket of this process's in {@link #folder()}, made readable by the user only.
     */
    public static McpServer start(Host host) throws IOException {
        var folder = folder();
        Files.createDirectories(folder);
        try {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException _) {
            // Not a POSIX file system: the folder is as private as the system makes it.
        }
        var socket = folder.resolve("ide-" + ProcessHandle.current().pid() + ".sock");
        Files.deleteIfExists(socket);
        var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        var started = new McpServer(socket, host, server);
        Thread.ofVirtual().name("mcp-accept").start(started::accept);
        return started;
    }

    public Path socket() {
        return socket;
    }

    private void accept() {
        while (!closed) {
            try {
                var channel = server.accept();
                Thread.ofVirtual().name("mcp-connection").start(() -> serve(channel));
            } catch (IOException _) {
                return;
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            server.close();
            Files.deleteIfExists(socket);
        } catch (IOException _) {
            // Gone already.
        }
    }

    // A connection.

    private void serve(SocketChannel channel) {
        try (channel) {
            var in = new BufferedReader(new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8));
            var connection = new Connection(Channels.newOutputStream(channel));
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                connection.receive(line);
            }
        } catch (IOException _) {
            // The agent went away.
        }
    }

    /**
     * One agent's connection: who it is, once its hello says, and the lock its answers are written under.
     */
    private final class Connection {

        private final OutputStream out;
        private final Object writing = new Object();
        private Caller caller = new Caller("", List.of());
        private boolean greeted;

        Connection(OutputStream out) {
            this.out = out;
        }

        void receive(String line) throws IOException {
            JsonValue message;
            try {
                message = JsonData.parse(line);
            } catch (IllegalArgumentException e) {
                send(error(null, -32700, "Not JSON: " + e.getMessage()));
                return;
            }
            if (!greeted && (JsonData.member(message, "decaf4j") != null)) {
                greeted = true;
                caller = callerOf(message);
                send(JsonData.object(Map.of("decaf4j", JsonString.of("welcome"), "known", JsonBoolean.of(host.knows(caller)))));
                return;
            }
            greeted = true;
            var id = JsonData.member(message, "id");
            var method = JsonData.string(message, "method", "");
            if (id == null) {
                // A notification (initialized, cancelled) or a response: nothing to answer.
                return;
            }
            var params = JsonData.member(message, "params");
            var asked = caller;
            if (!method.equals("tools/call")) {
                // Quick to answer, and initialize must be answered before what is sent after it.
                send(answer(asked, id, method, params));
                return;
            }
            Thread.ofVirtual().name("mcp-" + method).start(() -> {
                try {
                    send(answer(asked, id, method, params));
                } catch (IOException _) {
                    // The agent went away before the answer.
                }
            });
        }

        private void send(JsonObject message) throws IOException {
            var bytes = (JsonData.compact(message) + "\n").getBytes(StandardCharsets.UTF_8);
            synchronized (writing) {
                out.write(bytes);
                out.flush();
            }
        }
    }

    private static Caller callerOf(JsonValue hello) {
        var processes = new ArrayList<Long>();
        for (var each : JsonData.list(hello, "processes")) {
            var pid = JsonData.whole(each, -1);
            if (pid > 0) {
                processes.add(pid);
            }
        }
        return new Caller(JsonData.string(hello, "terminal", ""), processes);
    }

    private JsonObject answer(Caller caller, JsonValue id, String method, JsonValue params) {
        try {
            return switch (method) {
                case "initialize" -> result(id, initialize(caller, params));
                case "ping" -> result(id, JsonObject.of(Map.of()));
                case "tools/list" -> result(id, toolList(caller));
                case "tools/call" -> result(id, call(caller, params));
                default -> error(id, -32601, "No method " + method);
            };
        } catch (RuntimeException e) {
            return error(id, -32603, String.valueOf(e.getMessage()));
        }
    }

    private JsonObject initialize(Caller caller, JsonValue params) {
        var asked = JsonData.string(params, "protocolVersion", "");
        var version = PROTOCOLS.contains(asked) ? asked : PROTOCOLS.getFirst();
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("protocolVersion", JsonString.of(version));
        members.put("capabilities", JsonData.object(Map.of("tools", JsonData.object(Map.of("listChanged", JsonBoolean.of(false))))));
        members.put("serverInfo", JsonData.object(Map.of("name", JsonString.of("decaf4j"), "version", JsonString.of("1"))));
        members.put("instructions", JsonData.text(host.instructions(caller)));
        return JsonData.object(members);
    }

    private JsonObject toolList(Caller caller) {
        var tools = new ArrayList<JsonValue>();
        for (var tool : host.tools(caller)) {
            var members = new LinkedHashMap<String, JsonValue>();
            members.put("name", JsonString.of(tool.name()));
            members.put("title", JsonData.text(tool.title()));
            members.put("description", JsonString.of(tool.description()));
            members.put("inputSchema", tool.schema());
            var hints = new LinkedHashMap<String, JsonValue>();
            hints.put("title", JsonData.text(tool.title()));
            hints.put("readOnlyHint", JsonBoolean.of(tool.readOnly()));
            hints.put("openWorldHint", JsonBoolean.of(false));
            members.put("annotations", JsonData.object(hints));
            tools.add(JsonData.object(members));
        }
        return JsonData.object(Map.of("tools", JsonArray.of(tools)));
    }

    private JsonObject call(Caller caller, JsonValue params) {
        var name = JsonData.string(params, "name", "");
        var arguments = JsonData.member(params, "arguments");
        var tool = host.tools(caller).stream().filter(each -> each.name().equals(name)).findFirst().orElse(null);
        if (tool == null) {
            return content("No tool " + name + " here: tools/list says which there are.", true);
        }
        try {
            return content(tool.handler().call(caller, (arguments == null) ? JsonObject.of(Map.of()) : arguments), false);
        } catch (ToolException e) {
            return content(e.getMessage(), true);
        } catch (RuntimeException e) {
            return content(name + " failed: " + e, true);
        }
    }

    private static JsonObject content(String text, boolean error) {
        var item = JsonData.object(Map.of("type", JsonString.of("text"), "text", JsonString.of(text)));
        return JsonData.object(Map.of("content", JsonArray.of(List.of(item)), "isError", JsonBoolean.of(error)));
    }

    private static JsonObject result(JsonValue id, JsonObject result) {
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("jsonrpc", JsonString.of("2.0"));
        members.put("id", id);
        members.put("result", result);
        return JsonData.object(members);
    }

    private static JsonObject error(JsonValue id, int code, String message) {
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("jsonrpc", JsonString.of("2.0"));
        members.put("id", (id == null) ? JsonNull.of() : id);
        members.put("error", JsonData.object(Map.of("code", JsonNumber.of(code), "message", JsonString.of(message))));
        return JsonData.object(members);
    }

    /**
     * The JSON schema of a tool's arguments: an object of {@code properties}, those in {@code required} required.
     */
    public static JsonObject schema(Map<String, JsonObject> properties, Set<String> required) {
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("type", JsonString.of("object"));
        members.put("properties", JsonObject.of(new LinkedHashMap<String, JsonValue>(properties)));
        if (!required.isEmpty()) {
            members.put("required", JsonArray.of(required.stream().sorted().map(each -> (JsonValue) JsonString.of(each)).toList()));
        }
        return JsonData.object(members);
    }

    /**
     * A property of a tool's arguments: its JSON type and what it is.
     */
    public static JsonObject property(String type, String description) {
        if (type.equals("array")) {
            return JsonData.object(Map.of(
                "type", JsonString.of("array"),
                "items", JsonData.object(Map.of("type", JsonString.of("string"))),
                "description", JsonString.of(description)
            ));
        }
        return JsonData.object(Map.of("type", JsonString.of(type), "description", JsonString.of(description)));
    }
}
