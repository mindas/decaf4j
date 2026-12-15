package decaf4j.git;

/**
 * How a command that can stop on conflicts ended: whether it left conflicts to resolve, and what git printed.
 */
public value record Outcome(boolean conflicted, String output) {
}
