package decaf4j.git;

import java.io.IOException;

/**
 * A git command that failed or could not run. The message is what git said on stderr, or a description of why it did
 * not run; {@link #result()} is null in the second case.
 */
public final class GitException extends IOException {

    private final transient Git.Result result;

    public GitException(String message, Git.Result result) {
        super(message);
        this.result = result;
    }

    /**
     * Describes a failed command by git's own message, falling back to its output and exit code.
     */
    public static GitException of(Git.Result result) {
        var text = result.errors().strip();
        if (text.isEmpty()) {
            text = result.out().strip();
        }
        if (text.isEmpty()) {
            text = String.join(" ", result.command()) + " exited with " + result.exitCode();
        }
        return new GitException(text, result);
    }

    public Git.Result result() {
        return result;
    }
}
