package decaf4j.git;

/**
 * A stash entry: {@code ref} is its name ("stash@{0}"), {@code commit} the stash commit, whose first parent is the
 * commit the changes were made on.
 */
public value record Stash(int index, String ref, String commit, String message) {
}
