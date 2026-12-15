package decaf4j.git;

import java.time.Instant;

/**
 * Who last changed one line of a file, as {@code git blame} tells it: the commit, its author, when they wrote it, and
 * the commit's subject. A line that is not committed yet has an all-zero commit id.
 */
public value record BlameLine(String commit, String author, String email, Instant time, String summary) {

    public boolean committed() {
        return !commit.chars().allMatch(c -> c == '0');
    }

    public String shortId() {
        return commit.substring(0, Math.min(8, commit.length()));
    }
}
