package decaf4j.git;

/**
 * A local or remote-tracking branch. {@code name} is the short name ("main", "origin/main"); for a remote branch,
 * {@code remote} and {@code remoteBranch} split it ("origin", "main"). {@code worktree} is the working tree that has
 * the branch checked out, if any.
 */
public value record Branch(String name,
                     String ref,
                     String remote,
                     String remoteBranch,
                     boolean current,
                     String commit,
                     String upstream,
                     int ahead,
                     int behind,
                     boolean upstreamGone,
                     String subject,
                     String worktree) {

    public boolean isRemote() {
        return remote != null;
    }

    /**
     * How the branch stands against its upstream, for lists: "↑1 ↓2", "gone" or "".
     */
    public String tracking() {
        if (upstreamGone) {
            return "upstream gone";
        }
        var parts = new StringBuilder();
        if (ahead > 0) {
            parts.append("↑").append(ahead);
        }
        if (behind > 0) {
            parts.append(parts.isEmpty() ? "" : " ").append("↓").append(behind);
        }
        return parts.toString();
    }
}
