package decaf4j.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where a working tree keeps its repository, and the few small files in it that can be read directly instead of
 * running git: which branch HEAD names, and which operation is in progress. These are read often (the window checks
 * them every couple of seconds), and their formats have been stable since git began; everything else goes through
 * git itself.
 *
 * <p>A working tree's {@code .git} is either the repository folder, or, in a linked worktree or a submodule, a file
 * holding {@code gitdir: <path>}. A linked worktree's folder has its own HEAD, index and operation markers, and a
 * {@code commondir} file naming the main repository, which holds the refs shared by all worktrees.
 */
public value record GitDir(Path workTree, Path gitDir, Path commonDir) {

    /**
     * What HEAD names: a branch (which may not have commits yet) or, when detached, a commit id.
     */
    public value record Head(String branch, String detached) {
    }

    /**
     * Finds the working tree that contains {@code path}, looking up from it; null when there is none.
     */
    public static GitDir find(Path path) {
        var current = path.toAbsolutePath().normalize();
        if (!Files.isDirectory(current)) {
            current = current.getParent();
        }
        while (current != null) {
            var dotGit = current.resolve(".git");
            if (Files.isDirectory(dotGit) && Files.isRegularFile(dotGit.resolve("HEAD"))) {
                return of(current, dotGit);
            }
            if (Files.isRegularFile(dotGit)) {
                var linked = linkedGitDir(dotGit);
                if (linked != null) {
                    return of(current, linked);
                }
            }
            current = current.getParent();
        }
        return null;
    }

    /**
     * Describes a working tree whose repository folder is known.
     */
    public static GitDir of(Path workTree, Path gitDir) {
        var common = gitDir;
        var commonFile = gitDir.resolve("commondir");
        if (Files.isRegularFile(commonFile)) {
            var named = readFirstLine(commonFile);
            if ((named != null) && !named.isEmpty()) {
                common = gitDir.resolve(named).normalize();
            }
        }
        return new GitDir(workTree, gitDir, common);
    }

    private static Path linkedGitDir(Path dotGitFile) {
        var line = readFirstLine(dotGitFile);
        if ((line == null) || !line.startsWith("gitdir:")) {
            return null;
        }
        var target = dotGitFile.getParent().resolve(line.substring("gitdir:".length()).strip()).normalize();
        return Files.isDirectory(target) ? target : null;
    }

    /**
     * Reads HEAD; null if it cannot be read.
     */
    public Head head() {
        var line = readFirstLine(gitDir.resolve("HEAD"));
        if (line == null) {
            return null;
        }
        if (line.startsWith("ref:")) {
            var ref = line.substring("ref:".length()).strip();
            var branch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : ref;
            return new Head(branch, null);
        }
        return new Head(null, line);
    }

    /**
     * The operation in progress in this working tree, told by the marker files git leaves while it waits.
     */
    public Operation operation() {
        var rebaseApply = gitDir.resolve("rebase-apply");
        if (Files.isDirectory(rebaseApply)) {
            return Files.exists(rebaseApply.resolve("applying")) ? Operation.APPLYING_PATCHES : Operation.REBASING;
        }
        if (Files.isDirectory(gitDir.resolve("rebase-merge"))) {
            return Operation.REBASING;
        }
        if (Files.exists(gitDir.resolve("MERGE_HEAD"))) {
            return Operation.MERGING;
        }
        if (Files.exists(gitDir.resolve("CHERRY_PICK_HEAD"))) {
            return Operation.CHERRY_PICKING;
        }
        if (Files.exists(gitDir.resolve("REVERT_HEAD"))) {
            return Operation.REVERTING;
        }
        return Operation.NONE;
    }

    /**
     * A file in this working tree's repository folder, such as MERGE_MSG; null when it does not exist.
     */
    public String read(String name) {
        try {
            var file = gitDir.resolve(name);
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        } catch (IOException _) {
            return null;
        }
    }

    /**
     * A string that changes whenever git does something to this working tree: moves HEAD, changes the index, updates
     * refs, fetches, starts or ends an operation. Cheap enough to compute every second or two, to know when the status
     * needs reading again.
     */
    public String fingerprint() {
        var parts = new StringBuilder();
        parts.append(read("HEAD"));
        for (var file : new Path[] {
            gitDir.resolve("index"),
            gitDir.resolve("HEAD"),
            gitDir.resolve("MERGE_HEAD"),
            gitDir.resolve("CHERRY_PICK_HEAD"),
            gitDir.resolve("REVERT_HEAD"),
            gitDir.resolve("FETCH_HEAD"),
            gitDir.resolve("rebase-merge"),
            gitDir.resolve("rebase-apply"),
            gitDir.resolve("logs").resolve("HEAD"),
            commonDir.resolve("packed-refs"),
            commonDir.resolve("refs").resolve("stash"),
            commonDir.resolve("logs").resolve("refs").resolve("stash"),
            commonDir.resolve("worktrees")
        }) {
            parts.append('|');
            try {
                parts.append(Files.getLastModifiedTime(file).toMillis()).append(':').append(Files.size(file));
            } catch (IOException _) {
                parts.append('-');
            }
        }
        return parts.toString();
    }

    private static String readFirstLine(Path file) {
        try {
            var content = Files.readString(file, StandardCharsets.UTF_8);
            var end = content.indexOf('\n');
            return ((end < 0) ? content : content.substring(0, end)).strip();
        } catch (IOException _) {
            return null;
        }
    }
}
