package decaf4j.git;

import java.time.Instant;
import java.util.List;

/**
 * A commit in a log: its id, parents, author, time, subject line and the refs that point at it ("HEAD -> main",
 * "origin/main", "tag: v1").
 */
public value record Commit(String id,
                     List<String> parents,
                     String author,
                     String email,
                     Instant time,
                     String subject,
                     List<String> refs) {

    public String shortId() {
        return id.substring(0, Math.min(8, id.length()));
    }

    public boolean isMerge() {
        return parents.size() > 1;
    }
}
