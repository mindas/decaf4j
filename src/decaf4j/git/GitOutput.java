package decaf4j.git;

import com.google.common.collect.HashBasedTable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Reads git's machine-readable output. Each format here is one git documents as stable for scripts: porcelain v2
 * status, {@code for-each-ref} and {@code log} with our own separators, NUL-separated name-status, porcelain worktree
 * lists, and porcelain blame. Human-readable output is never parsed.
 */
final class GitOutput {

    /**
     * The line that starts each line's entry in porcelain blame: commit id (SHA-1 or SHA-256), line in that commit,
     * line in the file, and, on a group's first line, how many lines the group has.
     */
    private static final Pattern BLAME_HEADER = Pattern.compile("^([0-9a-f]{40}|[0-9a-f]{64}) \\d+ (\\d+)( \\d+)?$");

    /**
     * Separates the fields of a log or stash line; a byte that never occurs in names, subjects or ids.
     */
    static final String FIELD = "\u001f";

    /**
     * Ends each record of a log.
     */
    static final String RECORD = "\u001e";

    private GitOutput() {
    }

    /**
     * Splits NUL-terminated output into its entries, without the empty one after the last NUL.
     */
    static List<String> nulSeparated(byte[] output) {
        var text = new String(output, StandardCharsets.UTF_8);
        if (text.isEmpty()) {
            return List.of();
        }
        var parts = new ArrayList<>(Arrays.asList(text.split("\0", -1)));
        if (parts.getLast().isEmpty()) {
            parts.removeLast();
        }
        return parts;
    }

    /**
     * Reads {@code git status --porcelain=v2 --branch -z}; with {@code --ignored}, the ignored paths go apart from the
     * changed files.
     */
    static Status status(byte[] output, Operation operation) {
        String branch = null;
        String head = null;
        String upstream = null;
        var ahead = 0;
        var behind = 0;
        var files = new ArrayList<FileStatus>();
        var ignored = new ArrayList<String>();
        var entries = nulSeparated(output);
        for (var i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            if (entry.startsWith("# branch.oid ")) {
                var value = entry.substring("# branch.oid ".length());
                head = value.equals("(initial)") ? null : value;
            } else if (entry.startsWith("# branch.head ")) {
                var value = entry.substring("# branch.head ".length());
                branch = value.equals("(detached)") ? null : value;
            } else if (entry.startsWith("# branch.upstream ")) {
                upstream = entry.substring("# branch.upstream ".length());
            } else if (entry.startsWith("# branch.ab ")) {
                var counts = entry.substring("# branch.ab ".length()).split(" ");
                ahead = Math.abs(Integer.parseInt(counts[0]));
                behind = Math.abs(Integer.parseInt(counts[1]));
            } else if (entry.startsWith("1 ")) {
                var fields = entry.split(" ", 9);
                files.add(new FileStatus(fields[8], null, fields[1].charAt(0), fields[1].charAt(1), FileStatus.Kind.CHANGED));
            } else if (entry.startsWith("2 ")) {
                var fields = entry.split(" ", 10);
                var original = entries.get(++i);
                files.add(new FileStatus(fields[9], original, fields[1].charAt(0), fields[1].charAt(1), FileStatus.Kind.RENAMED));
            } else if (entry.startsWith("u ")) {
                var fields = entry.split(" ", 11);
                files.add(new FileStatus(fields[10], null, fields[1].charAt(0), fields[1].charAt(1), FileStatus.Kind.CONFLICTED));
            } else if (entry.startsWith("? ")) {
                files.add(new FileStatus(entry.substring(2), null, '.', '?', FileStatus.Kind.UNTRACKED));
            } else if (entry.startsWith("! ")) {
                ignored.add(entry.substring(2));
            }
        }
        return new Status(branch, head, upstream, ahead, behind, List.copyOf(files), List.copyOf(ignored), operation);
    }

    /**
     * The {@code for-each-ref} format that {@link #branches} reads: NUL between fields, one ref per line.
     */
    static final String BRANCH_FORMAT = String.join(
        "%00",
        "%(refname)",
        "%(objectname)",
        "%(upstream:short)",
        "%(upstream:track,nobracket)",
        "%(HEAD)",
        "%(worktreepath)",
        "%(symref)",
        "%(contents:subject)"
    );

    /**
     * Reads {@code git for-each-ref --format=BRANCH_FORMAT refs/heads refs/remotes}; {@code remotes} are the remote
     * names, to split a remote branch's name where the remote's name ends.
     */
    static List<Branch> branches(String output, Set<String> remotes) {
        var branches = new ArrayList<Branch>();
        for (var line : output.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            var fields = line.split("\0", -1);
            if (fields.length < 8) {
                continue;
            }
            var ref = fields[0];
            if (!fields[6].isEmpty()) {
                // A symbolic ref such as origin/HEAD only points at another branch.
                continue;
            }
            String name;
            String remote = null;
            String remoteBranch = null;
            if (ref.startsWith("refs/heads/")) {
                name = ref.substring("refs/heads/".length());
            } else if (ref.startsWith("refs/remotes/")) {
                name = ref.substring("refs/remotes/".length());
                remote = remoteOf(name, remotes);
                remoteBranch = name.substring(remote.length() + 1);
            } else {
                continue;
            }
            var track = fields[3];
            branches.add(new Branch(
                name,
                ref,
                remote,
                remoteBranch,
                fields[4].equals("*"),
                fields[1],
                fields[2].isEmpty() ? null : fields[2],
                count(track, "ahead "),
                count(track, "behind "),
                track.contains("gone"),
                fields[7],
                fields[5].isEmpty() ? null : fields[5]
            ));
        }
        return branches;
    }

    /**
     * The longest known remote name that {@code name} starts with followed by '/', or the part before the first '/'.
     */
    private static String remoteOf(String name, Set<String> remotes) {
        String best = null;
        for (var remote : remotes) {
            if (name.startsWith(remote + "/") && ((best == null) || (remote.length() > best.length()))) {
                best = remote;
            }
        }
        if (best != null) {
            return best;
        }
        var slash = name.indexOf('/');
        return (slash < 0) ? name : name.substring(0, slash);
    }

    private static int count(String track, String word) {
        var at = track.indexOf(word);
        if (at < 0) {
            return 0;
        }
        var end = at + word.length();
        while ((end < track.length()) && Character.isDigit(track.charAt(end))) {
            end++;
        }
        return Integer.parseInt(track.substring(at + word.length(), end));
    }

    /**
     * The {@code log} format that {@link #log} reads.
     */
    static final String LOG_FORMAT = "%H%x1f%P%x1f%an%x1f%ae%x1f%at%x1f%D%x1f%s%x1e";

    /**
     * Reads {@code git log --format=LOG_FORMAT}.
     */
    static List<Commit> log(String output) {
        var commits = new ArrayList<Commit>();
        for (var record : output.split(RECORD)) {
            var trimmed = record.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            var fields = trimmed.split(FIELD, -1);
            if (fields.length < 7) {
                continue;
            }
            var parents = fields[1].isEmpty() ? List.<String>of() : List.of(fields[1].split(" "));
            var refs = fields[5].isEmpty() ? List.<String>of() : List.of(fields[5].split(", "));
            var time = Instant.ofEpochSecond(Long.parseLong(fields[4]));
            commits.add(new Commit(fields[0], parents, fields[2], fields[3], time, fields[6], refs));
        }
        return commits;
    }

    /**
     * Reads {@code git blame --porcelain}: one entry per line of the file, in the file's order. Each entry starts with
     * a header line and ends with the line's text after a tab; a commit's author, time and summary come only in the
     * first entry for that commit, so they are remembered by commit id.
     */
    static List<BlameLine> blame(byte[] output) {
        var commits = HashBasedTable.<String, String, String>create();
        var byLine = new TreeMap<Integer, String>();
        String commit = null;
        var finalLine = 0;
        for (var line : new String(output, StandardCharsets.UTF_8).split("\n", -1)) {
            if (commit == null) {
                var header = BLAME_HEADER.matcher(line);
                if (header.matches()) {
                    commit = header.group(1);
                    finalLine = Integer.parseInt(header.group(2));
                }
            } else if (line.startsWith("\t")) {
                byLine.put(finalLine, commit);
                commit = null;
            } else {
                var space = line.indexOf(' ');
                var key = (space < 0) ? line : line.substring(0, space);
                var value = (space < 0) ? "" : line.substring(space + 1);
                if (!commits.contains(commit, key)) {
                    commits.put(commit, key, value);
                }
            }
        }
        var lines = new ArrayList<BlameLine>(byLine.size());
        for (var id : byLine.values()) {
            var fields = commits.row(id);
            var email = fields.getOrDefault("author-mail", "");
            if (email.startsWith("<") && email.endsWith(">")) {
                email = email.substring(1, email.length() - 1);
            }
            var time = Instant.ofEpochSecond(Long.parseLong(fields.getOrDefault("author-time", "0")));
            lines.add(new BlameLine(id, fields.getOrDefault("author", ""), email, time, fields.getOrDefault("summary", "")));
        }
        return lines;
    }

    /**
     * Reads {@code git diff --name-status -z}: a status (with a score for renames and copies), then one path, or two
     * for a rename or copy.
     */
    static List<ChangedFile> nameStatus(byte[] output) {
        var files = new ArrayList<ChangedFile>();
        var entries = nulSeparated(output);
        var i = 0;
        while (i < entries.size()) {
            var status = entries.get(i++).charAt(0);
            if ((status == 'R') || (status == 'C')) {
                var from = entries.get(i++);
                var to = entries.get(i++);
                files.add(new ChangedFile(status, to, from));
            } else {
                files.add(new ChangedFile(status, entries.get(i++), null));
            }
        }
        return files;
    }

    /**
     * Reads {@code git worktree list --porcelain}: one block of "key value" lines per worktree, blank lines between.
     * The first is the main worktree.
     */
    static List<Worktree> worktrees(String output) {
        var worktrees = new ArrayList<Worktree>();
        for (var block : output.split("\n\n")) {
            Path path = null;
            String head = null;
            String branch = null;
            var bare = false;
            var locked = false;
            var prunable = false;
            for (var line : block.split("\n")) {
                if (line.startsWith("worktree ")) {
                    path = Path.of(line.substring("worktree ".length()));
                } else if (line.startsWith("HEAD ")) {
                    head = line.substring("HEAD ".length());
                } else if (line.startsWith("branch ")) {
                    var ref = line.substring("branch ".length());
                    branch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : ref;
                } else if (line.equals("bare")) {
                    bare = true;
                } else if (line.equals("locked") || line.startsWith("locked ")) {
                    locked = true;
                } else if (line.equals("prunable") || line.startsWith("prunable ")) {
                    prunable = true;
                }
            }
            if (path != null) {
                worktrees.add(new Worktree(path, head, branch, worktrees.isEmpty(), bare, locked, prunable));
            }
        }
        return worktrees;
    }

    /**
     * The {@code stash list} format that {@link #stashes} reads.
     */
    static final String STASH_FORMAT = "%gd%x1f%H%x1f%gs";

    static List<Stash> stashes(String output) {
        var stashes = new ArrayList<Stash>();
        for (var line : output.split("\n")) {
            var fields = line.split(FIELD, -1);
            if (fields.length < 3) {
                continue;
            }
            var ref = fields[0];
            var open = ref.indexOf('{');
            var close = ref.indexOf('}');
            var index = ((open >= 0) && (close > open)) ? Integer.parseInt(ref.substring(open + 1, close)) : stashes.size();
            stashes.add(new Stash(index, ref, fields[1], fields[2]));
        }
        return stashes;
    }
}
