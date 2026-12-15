package decaf4j.git;

import java.util.List;

/**
 * The state of a working tree: the branch (null when HEAD is detached), the commit HEAD names (null before the first
 * commit), the upstream branch with how far ahead and behind of it the branch is, the changed files, the paths git ignores
 * (a folder that is ignored as a whole once, ending in {@code /}, relative to the working tree like the files), and
 * any operation stopped part way.
 */
public value record Status(String branch,
                           String head,
                           String upstream,
                           int ahead,
                           int behind,
                           List<FileStatus> files,
                           List<String> ignored,
                           Operation operation) {

    public List<FileStatus> conflicts() {
        return files.stream().filter(FileStatus::isConflicted).toList();
    }

    public List<FileStatus> staged() {
        return files.stream().filter(FileStatus::isStaged).toList();
    }

    public List<FileStatus> unstaged() {
        return files.stream().filter(FileStatus::isUnstaged).toList();
    }

    public boolean isClean() {
        return files.isEmpty();
    }

    /**
     * The branch name, or a short commit id in brackets when HEAD is detached.
     */
    public String headName() {
        if (branch != null) {
            return branch;
        }
        return (head == null) ? "(no commits)" : "(" + head.substring(0, Math.min(8, head.length())) + ")";
    }
}
