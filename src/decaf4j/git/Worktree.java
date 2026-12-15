package decaf4j.git;

import java.nio.file.Path;

/**
 * A working tree of a repository: the main one, or one added with {@code git worktree add}. {@code branch} is the short
 * name of the branch checked out, or null when HEAD is detached.
 */
public value record Worktree(Path path, String head, String branch, boolean main, boolean bare, boolean locked, boolean prunable) {
}
