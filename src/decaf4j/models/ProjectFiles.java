package decaf4j.models;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Which files of a project belong to it: folders of build output, dependencies and tool state are left out of both the
 * project tree and the index.
 */
public final class ProjectFiles {

    private static final Set<String> IGNORED = Set.of(
        ".git",
        ".idea",
        ".gradle",
        ".bsp",
        ".metals",
        ".bloop",
        ".vscode",
        "node_modules",
        "target",
        "build",
        "out",
        "dist",
        "__pycache__"
    );

    /**
     * The most files {@link #list} gives, so a folder of dependencies cannot fill the memory.
     */
    public static final int MAX_LISTED = 200_000;

    private ProjectFiles() {
    }

    /**
     * The files of a project, in no particular order: those the project tree shows, and with {@code withIgnored} those
     * in the folders it leaves out and in {@code .decaf4j} too, though never those of {@code .git}. At most
     * {@link #MAX_LISTED}; it stops early, with what it has, when {@code cancelled} says so. Folders it cannot read are
     * passed over.
     */
    public static List<Path> list(Path root, boolean withIgnored, BooleanSupplier cancelled) throws IOException {
        return list(root, withIgnored, true, cancelled);
    }

    /**
     * The files of a project as {@link #list(Path, boolean, BooleanSupplier)} gives them, and without
     * {@code withWorktrees} none of the git worktrees inside it, such as those agents keep in {@code .claude/worktrees}:
     * each is a whole copy of the project, and a few of them would fill the list before the project's own files.
     */
    public static List<Path> list(Path root, boolean withIgnored, boolean withWorktrees, BooleanSupplier cancelled)
            throws IOException {
        var files = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                if (cancelled.getAsBoolean() || (files.size() >= MAX_LISTED)) {
                    return FileVisitResult.TERMINATE;
                }
                if (dir.equals(root)) {
                    return FileVisitResult.CONTINUE;
                }
                var name = dir.getFileName().toString();
                var leftOut = isIgnored(dir) || name.equals(ProjectFolder.NAME);
                if (name.equals(".git") || (leftOut && !withIgnored) || (!withWorktrees && isWorktree(dir))) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && (files.size() < MAX_LISTED)) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    /**
     * Tells whether a folder is a git worktree linked to a repository: its {@code .git} is a file naming a folder in
     * the repository's {@code .git/worktrees}. A submodule's names one in {@code .git/modules}, and is not one.
     */
    public static boolean isWorktree(Path dir) {
        var git = dir.resolve(".git");
        if (!Files.isRegularFile(git)) {
            return false;
        }
        try (var lines = Files.lines(git)) {
            var first = lines.findFirst().orElse("").strip();
            return first.startsWith("gitdir:") && first.replace('\\', '/').contains("/worktrees/");
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
    }

    /**
     * Tells whether a folder holds build output, dependencies or tool state, which the tree and index leave out.
     */
    public static boolean isIgnored(Path path) {
        var name = path.getFileName();
        return (name != null) && IGNORED.contains(name.toString());
    }
}
