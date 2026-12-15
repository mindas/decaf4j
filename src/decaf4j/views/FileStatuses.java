package decaf4j.views;

import decaf4j.git.FileStatus;
import decaf4j.git.Status;
import decaf4j.views.ColorScheme.Key;
import java.awt.Color;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The git status of a working tree's files, by absolute path, to draw their names in the colour of it: {@code files}
 * has the key of each changed, untracked or ignored file, and a path under one of {@code ignoredFolders} is ignored
 * too. A file with no status (unchanged, or outside the working tree) keeps the colour of the list it is in.
 */
value record FileStatuses(Map<Path, Key> files, List<Path> ignoredFolders) {

    static final FileStatuses NONE = new FileStatuses(Map.of(), List.of());

    FileStatuses {
        files = Map.copyOf(files);
        ignoredFolders = List.copyOf(ignoredFolders);
    }

    /**
     * The statuses in {@code status}, of the working tree in {@code workTree}; none when either is null, as when the
     * project is not in a repository.
     */
    static FileStatuses of(Status status, Path workTree) {
        if ((status == null) || (workTree == null)) {
            return NONE;
        }
        var files = new HashMap<Path, Key>();
        for (var file : status.files()) {
            files.put(resolve(workTree, file.path()), key(file));
        }
        var folders = new ArrayList<Path>();
        for (var path : status.ignored()) {
            if (path.endsWith("/")) {
                folders.add(resolve(workTree, path.substring(0, path.length() - 1)));
            } else {
                files.putIfAbsent(resolve(workTree, path), Key.FILE_IGNORED);
            }
        }
        return new FileStatuses(files, folders);
    }

    /**
     * The colour key of a changed file's status: a conflict, untracked, deleted on either side, added to the index (or
     * copied), else modified (a rename included).
     */
    static Key key(FileStatus file) {
        if (file.isConflicted()) {
            return Key.FILE_CONFLICTED;
        }
        if (file.kind() == FileStatus.Kind.UNTRACKED) {
            return Key.FILE_UNTRACKED;
        }
        if ((file.staged() == 'D') || (file.unstaged() == 'D')) {
            return Key.FILE_DELETED;
        }
        if ((file.staged() == 'A') || (file.staged() == 'C')) {
            return Key.FILE_ADDED;
        }
        return Key.FILE_MODIFIED;
    }

    /**
     * The colour key of a file's or folder's status, or null when it has none.
     */
    Key keyOf(Path path) {
        var normalized = path.toAbsolutePath().normalize();
        var key = files.get(normalized);
        if (key != null) {
            return key;
        }
        for (var folder : ignoredFolders) {
            if (normalized.startsWith(folder)) {
                return Key.FILE_IGNORED;
            }
        }
        return null;
    }

    /**
     * The colour of a file's or folder's name for its status in the scheme in use, or null when it has none.
     */
    Color color(Path path) {
        var key = keyOf(path);
        return (key == null) ? null : Theme.color(key);
    }

    private static Path resolve(Path workTree, String relative) {
        return workTree.resolve(relative).toAbsolutePath().normalize();
    }
}
