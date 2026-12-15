package decaf4j.git;

import java.util.List;

/**
 * What pushing the current branch sends, as {@link Repository#outgoing} found it: the branch and the commit it is at
 * ({@code head}), the remote and the branch there it goes to, whether the branch has an upstream set ({@code tracked})
 * and whether the remote has that branch yet ({@code exists}, as of the last fetch), the commits the remote does not
 * have, newest first ({@code more} when there were more than are listed), how many commits the remote branch has that
 * the local one does not ({@code behind}, as of the last fetch: a push without force is then refused), and the files
 * the commits change, between {@code base} and {@code head}.
 */
public value record Outgoing(String branch,
                             String head,
                             String remote,
                             String remoteBranch,
                             boolean tracked,
                             boolean exists,
                             List<Commit> commits,
                             boolean more,
                             int behind,
                             String base,
                             List<ChangedFile> files) {

    public Outgoing {
        commits = List.copyOf(commits);
        files = List.copyOf(files);
    }

    /**
     * The branch the commits go to, as {@code origin/main}.
     */
    public String target() {
        return remote + "/" + remoteBranch;
    }
}
