package decaf4j.git;

/**
 * The three versions git keeps of a conflicted file: the common ancestor (stage 1), ours (stage 2) and theirs
 * (stage 3). A side that does not have the file (it was added on one side only, or deleted) is null.
 */
public value record ConflictVersions(String path, byte[] base, byte[] ours, byte[] theirs) {
}
