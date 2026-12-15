package decaf4j.git;

import decaf4j.process.Processes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the git command-line tool. Every command runs without a shell, with stdin closed or fed from a string, and with
 * a timeout; nothing git does can prompt, open an editor or a pager, or colour its output. Only git's machine-readable
 * formats are parsed by callers, and success is told by the exit code, so the wording of git's messages, which varies
 * between versions and languages, never matters.
 *
 * <p>Some settings are pinned for every command because they change output that is parsed: colours, path quoting and
 * external diff tools. Settings that should apply, such as hooks, signing, credentials and attribute filters, are left
 * to the user's configuration.
 */
public value class Git {

    /**
     * The oldest git this works with: 2.23 brought {@code git switch} and {@code git restore}.
     */
    public static final GitVersion MINIMUM_VERSION = new GitVersion(2, 23, 0);

    /**
     * How long a local command may take.
     */
    public static final Duration LOCAL_TIMEOUT = Duration.ofMinutes(2);

    /**
     * How long a command that talks to a remote may take.
     */
    public static final Duration NETWORK_TIMEOUT = Duration.ofMinutes(15);

    private static final List<String> PINNED_SETTINGS = List.of(
        "-c", "color.ui=false",
        "-c", "core.quotePath=false",
        "-c", "core.pager=cat",
        "-c", "diff.external=",
        "-c", "advice.detachedHead=false",
        "-c", "advice.statusHints=false"
    );

    /**
     * What a command printed and how it ended.
     */
    public value record Result(List<String> command, int exitCode, byte[] output, String errors) {

        public boolean ok() {
            return exitCode == 0;
        }

        public String out() {
            return new String(output, StandardCharsets.UTF_8);
        }

        /**
         * The output without its trailing line break, for commands that print a single value.
         */
        public String line() {
            return out().strip();
        }
    }

    private final String executable;
    private final Map<String, String> environment;

    /**
     * Creates a runner for the given git executable, with extra environment variables for every command (tests use
     * them to isolate git from the user's configuration).
     */
    public Git(String executable, Map<String, String> environment) {
        this.executable = executable;
        this.environment = Map.copyOf(environment);
    }

    /**
     * The git on the PATH, or the one named by the {@code DECAF4J_GIT} environment variable.
     */
    public static Git system() {
        var named = System.getenv("DECAF4J_GIT");
        return new Git(((named == null) || named.isBlank()) ? "git" : named, Map.of());
    }

    /**
     * The same git with more environment variables.
     */
    public Git withEnvironment(Map<String, String> more) {
        var merged = new HashMap<>(environment);
        merged.putAll(more);
        return new Git(executable, merged);
    }

    /**
     * Returns the installed version, or throws when git cannot be started.
     */
    public GitVersion version() throws GitException {
        var result = run(null, null, LOCAL_TIMEOUT, List.of("version"));
        if (!result.ok()) {
            throw new GitException("git does not run: " + result.errors().strip(), result);
        }
        return GitVersion.parse(result.line());
    }

    /**
     * Throws a readable error when git is missing or older than {@link #MINIMUM_VERSION}.
     */
    public GitVersion requireSupportedVersion() throws GitException {
        var version = version();
        if (version.compareTo(MINIMUM_VERSION) < 0) {
            throw new GitException("git " + version + " is too old: decaf4j needs git " + MINIMUM_VERSION + " or newer", null);
        }
        return version;
    }

    /**
     * Runs a local command in {@code directory} and returns its result whatever the exit code.
     */
    public Result run(Path directory, String... arguments) throws GitException {
        return run(directory, null, LOCAL_TIMEOUT, List.of(arguments));
    }

    /**
     * Runs a local command and returns its output, or throws if it failed.
     */
    public Result check(Path directory, String... arguments) throws GitException {
        return checked(run(directory, null, LOCAL_TIMEOUT, List.of(arguments)));
    }

    /**
     * Throws when a result is a failure; returns it otherwise.
     */
    public static Result checked(Result result) throws GitException {
        if (!result.ok()) {
            throw GitException.of(result);
        }
        return result;
    }

    /**
     * Runs a command, feeding {@code input} to its stdin when it is not null.
     */
    public Result run(Path directory, String input, Duration timeout, List<String> arguments) throws GitException {
        var command = new ArrayList<String>();
        command.add(executable);
        command.add("--no-pager");
        command.addAll(PINNED_SETTINGS);
        command.addAll(arguments);
        var env = new HashMap<String, String>();
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_EDITOR", "true");
        env.put("GIT_SEQUENCE_EDITOR", "true");
        env.put("GIT_MERGE_AUTOEDIT", "no");
        env.put("GIT_PAGER", "cat");
        env.put("GCM_INTERACTIVE", "never");
        env.put("LC_ALL", "C");
        env.put("LANGUAGE", "");
        env.putAll(environment);
        var shown = new ArrayList<String>();
        shown.add("git");
        shown.addAll(arguments);
        var name = String.join(" ", shown);
        try {
            var result = Processes.run(name, command, directory, input, timeout, env, null);
            return new Result(List.copyOf(shown), result.exitCode(), result.output(), result.errors());
        } catch (IOException e) {
            throw new GitException(e.getMessage(), null);
        }
    }
}
