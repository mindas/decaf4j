package decaf4j.flight;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A recording a JVM on a server makes with its own Flight Recorder. It is kept there, up to a size, and ends by itself
 * after a time, so it does even when decaf4j is gone or the connection is lost.
 *
 * <p>Identity class: it is one recording, which goes on until it is stopped.
 */
public final class RemoteRecording {

    /**
     * How much of a recording a server keeps: the oldest of it goes when there is more.
     */
    private static final int MEGABYTES = 64;

    /**
     * The longest a recording goes on; what the script clears away is older.
     */
    public static final Duration LONGEST = Duration.ofHours(8);

    private static final Duration QUICK = Duration.ofMinutes(2);

    private static final Duration SLOW = Duration.ofMinutes(10);

    private static final Pattern VERSION = Pattern.compile("(?m)^JDK (\\d+)(?:\\.(\\d+))?");

    private final RemoteShell shell;
    private final Server server;
    private final RemoteJvm jvm;
    private final RecordingSettings settings;
    private final String id;
    private final boolean others;
    private volatile boolean ended;

    private RemoteRecording(Server server, RemoteJvm jvm, RecordingSettings settings, String id, boolean others) {
        this.shell = new RemoteShell(server);
        this.server = server;
        this.jvm = jvm;
        this.settings = settings;
        this.id = id;
        this.others = others;
    }

    /**
     * The JVMs that run on a server, those that can be recorded first.
     */
    public static List<RemoteJvm> list(Server server) throws IOException {
        var listing = new RemoteShell(server).run(null, "", QUICK, "list");
        return RemoteJvm.parse(listing.out()).stream()
            .filter(jvm -> !server.isLocal() || (jvm.pid() != ProcessHandle.current().pid()))
            .sorted((a, b) -> a.reach().compareTo(b.reach()))
            .toList();
    }

    /**
     * Starts recording a JVM for {@code limit} at the most.
     *
     * @param allocations  whether to record allocations on a JVM older than 16 too, which costs more there
     */
    public static RemoteRecording start(Server server, RemoteJvm jvm, Duration limit, boolean allocations) throws IOException {
        if (jvm.reach() == RemoteJvm.Reach.NONE) {
            throw new IOException("It is run by " + jvm.user() + ": connect as that user, or with sudo");
        }
        var shell = new RemoteShell(server);
        var pid = pid(jvm);
        // Its number in its container is another; when it started is the same.
        var answer = shell.run(jvm, "", QUICK, "ask", pid, jvm.started(), "VM.version").out();
        var version = VERSION.matcher(answer);
        if (!version.find()) {
            throw new IOException("The JVM does not tell its version: " + answer.strip());
        }
        var first = Integer.parseInt(version.group(1));
        var java = ((first == 1) && (version.group(2) != null)) ? Integer.parseInt(version.group(2)) : first;
        var settings = new RecordingSettings(java, allocations);
        var bytes = new byte[6];
        new SecureRandom().nextBytes(bytes);
        var id = HexFormat.of().formatHex(bytes);
        var seconds = Math.clamp(limit.toSeconds(), 10, LONGEST.toSeconds());
        var started = shell.run(
            jvm,
            settings.text(),
            QUICK,
            "start",
            pid,
            jvm.started(),
            id,
            Long.toString(seconds),
            Integer.toString(MEGABYTES)
        );
        return new RemoteRecording(server, jvm, settings, id, started.out().contains("others"));
    }

    private static String pid(RemoteJvm jvm) {
        return Long.toString((jvm.reach() == RemoteJvm.Reach.DOCKER) ? jvm.innerPid() : jvm.pid());
    }

    /**
     * Brings what was recorded so far into {@code file}.
     */
    public void fetch(Path file) throws IOException {
        var result = shell.run(jvm, "", SLOW, "fetch", pid(jvm), jvm.started(), id);
        if (result.errors().contains("decaf4j-ended")) {
            ended = true;
        }
        Files.write(file, result.output());
    }

    /**
     * Ends the recording and removes what it left on the server.
     */
    public void stop() throws IOException {
        ended = true;
        shell.run(jvm, "", QUICK, "stop", pid(jvm), jvm.started(), id);
    }

    /**
     * What its files on the server are named after.
     */
    String id() {
        return id;
    }

    public Server server() {
        return server;
    }

    public RemoteJvm jvm() {
        return jvm;
    }

    public RecordingSettings settings() {
        return settings;
    }

    /**
     * Whether it was stopped, or its time was over when it was last fetched.
     */
    public boolean isEnded() {
        return ended;
    }

    /**
     * Whether the JVM was being recorded by something else already. Flight Recorder keeps the events of all recordings
     * together, so this one then has what the other asked for too, which may be environment variables.
     */
    public boolean hasOthers() {
        return others;
    }
}
