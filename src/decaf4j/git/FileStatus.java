package decaf4j.git;

/**
 * One changed file in {@code git status}. {@code staged} and {@code unstaged} are git's two status letters: what
 * changed between HEAD and the index, and between the index and the working tree, with '.' for no change. Paths are
 * relative to the working tree, with '/' between names.
 */
public value record FileStatus(String path, String originalPath, char staged, char unstaged, Kind kind) {

    public enum Kind {
        CHANGED,
        RENAMED,
        CONFLICTED,
        UNTRACKED
    }

    public boolean isStaged() {
        return ((kind == Kind.CHANGED) || (kind == Kind.RENAMED)) && (staged != '.');
    }

    public boolean isUnstaged() {
        return (kind == Kind.UNTRACKED) || (((kind == Kind.CHANGED) || (kind == Kind.RENAMED)) && (unstaged != '.'));
    }

    public boolean isConflicted() {
        return kind == Kind.CONFLICTED;
    }

    /**
     * Tells whether HEAD has no version of the file: it is untracked, or newly added to the index.
     */
    public boolean isNew() {
        return (kind == Kind.UNTRACKED) || (staged == 'A');
    }

    /**
     * What happened on each side of a conflict, in git's words.
     */
    public String conflictDescription() {
        return switch ("" + staged + unstaged) {
            case "DD" -> "both deleted";
            case "AU" -> "added by us";
            case "UD" -> "deleted by them";
            case "UA" -> "added by them";
            case "DU" -> "deleted by us";
            case "AA" -> "both added";
            case "UU" -> "both modified";
            default -> "conflict";
        };
    }

    /**
     * One letter for lists: A, M, D, R, C, U for a conflict, ? for untracked.
     */
    public char letter(boolean forStaged) {
        if (kind == Kind.CONFLICTED) {
            return 'U';
        }
        if (kind == Kind.UNTRACKED) {
            return '?';
        }
        return forStaged ? staged : unstaged;
    }
}
