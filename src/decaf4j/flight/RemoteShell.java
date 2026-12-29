package decaf4j.flight;

import decaf4j.process.ProcessResult;
import decaf4j.process.Processes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Runs decaf4j's script on a server, through the user's own {@code ssh}: its configuration, keys and jump hosts are what
 * ssh makes of them, and decaf4j never asks for a password. {@code DECAF4J_SSH} names another ssh to run.
 */
final value class RemoteShell {

    private static final int SSH_FAILED = 255;

    private final Server server;

    RemoteShell(Server server) {
        this.server = server;
    }

    /**
     * Runs a command of {@code remote.sh}, in {@code jvm}'s container when that is how it is reached; {@code settings} are
     * what a recording started has in it, else blank. Throws, with what the script or ssh said, when it fails.
     */
    ProcessResult run(RemoteJvm jvm, String settings, Duration timeout, String... arguments) throws IOException {
        var script = script().replace("@SETTINGS@", settings);
        var result = Processes.run(server.name(), command(jvm, List.of(arguments)), null, script, timeout, Map.of(), null);
        if (!result.ok()) {
            throw new IOException(problem(result));
        }
        return result;
    }

    List<String> command(RemoteJvm jvm, List<String> arguments) throws IOException {
        var remote = new ArrayList<String>();
        if (server.sudo()) {
            remote.addAll(List.of("sudo", "-n"));
        }
        if ((jvm != null) && (jvm.reach() == RemoteJvm.Reach.DOCKER)) {
            // As the JVM's own user and group, as only that may see its files.
            remote.addAll(List.of("docker", "exec", "-i", "-u", jvm.ids(), jvm.container()));
        }
        remote.addAll(List.of("sh", "-s", "--"));
        remote.addAll(arguments);
        if (server.isLocal()) {
            return remote;
        }
        for (var name : List.of(server.destination(), server.jump())) {
            // ssh would take these as options, or split them.
            if (name.startsWith("-") || name.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
                throw new IOException("\"" + name + "\" is no name of a server");
            }
        }
        var configured = System.getenv("DECAF4J_SSH");
        var command = new ArrayList<String>();
        command.add((configured == null) || configured.isBlank() ? "ssh" : configured);
        // Compressed, as recordings shrink to a third. ControlMaster=no uses a connection the user's configuration keeps
        // open, but makes none that would outlive the command.
        for (var option : List.of("BatchMode=yes", "ConnectTimeout=20", "ServerAliveInterval=15", "ControlMaster=no", "Compression=yes")) {
            command.addAll(List.of("-o", option));
        }
        command.addAll(List.of("-T", "-x"));
        if (!server.jump().isEmpty()) {
            command.addAll(List.of("-J", server.jump()));
        }
        command.addAll(List.of("--", server.destination()));
        command.add(remote.stream().map(RemoteShell::quoted).collect(Collectors.joining(" ")));
        return command;
    }

    /**
     * A word as the server's login shell reads it back whole.
     */
    private static String quoted(String word) {
        return word.matches("[\\w./=:@-]+") ? word : "'" + word.replace("'", "'\\''") + "'";
    }

    private String problem(ProcessResult result) {
        var errors = result.errors().strip();
        for (var line : errors.lines().toList()) {
            if (line.startsWith("decaf4j: ")) {
                return line.substring("decaf4j: ".length());
            }
        }
        var last = errors.isEmpty() ? "exit code " + result.exitCode() : errors.lines().toList().getLast();
        if (!server.isLocal() && (result.exitCode() == SSH_FAILED)) {
            return "ssh cannot connect: " + last + ". It must connect without asking anything: try \"ssh " + server.destination() +
                "\" in a terminal first";
        }
        if (server.sudo() && errors.contains("sudo")) {
            return "sudo needs a password there, which decaf4j cannot give: " + last;
        }
        return last;
    }

    private static String script() throws IOException {
        try (var in = RemoteShell.class.getResourceAsStream("/decaf4j/flight/remote.sh")) {
            if (in == null) {
                throw new IOException("decaf4j's script for servers is missing: build decaf4j again");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
