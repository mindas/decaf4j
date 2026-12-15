package decaf4j.git;

/**
 * A GitHub pull request: {@code head} is the branch with the changes, {@code base} the one they go into.
 */
public value record PullRequest(int number,
                          String title,
                          String author,
                          String head,
                          String base,
                          boolean draft,
                          String state,
                          String url,
                          boolean fromFork) {
}
