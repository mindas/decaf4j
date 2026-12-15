package decaf4j.git;

/**
 * What the two sides of a conflict are, for the merge window's panes. In a rebase, "ours" is the branch being rebased
 * onto and "theirs" the commit being replayed, which is the reverse of what people expect, so the labels say which is
 * which.
 */
public value record ConflictLabels(String ours, String theirs) {
}
