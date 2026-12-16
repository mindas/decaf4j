package decaf4j.git;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * A working tree of a git repository, and everything decaf4j does with it. Each method runs one or a few git
 * commands in the working tree and waits for them, so call them off the event dispatch thread.
 *
 * <p>File paths passed in and returned are relative to the working tree, with '/' between names, as git writes them.
 * Commands that can stop on conflicts (merge, rebase, pull, cherry-pick, revert, stash pop, squash) return an
 * {@link Outcome} instead of throwing when they do; any other failure throws a {@link GitException} with git's message.
 */
public value class Repository {

    private final Git git;
    private final Git reader;
    private final GitDir dir;

    private Repository(Git git, GitDir dir) {
        this.git = git;
        // Reading the status may refresh the index, taking its lock; this stops that, so a git command the user runs
        // in a terminal at the same moment never finds the index locked by us.
        this.reader = git.withEnvironment(Map.of("GIT_OPTIONAL_LOCKS", "0"));
        this.dir = dir;
    }

    /**
     * Opens the working tree that contains {@code path}, or returns null when it is not in one. Throws when git
     * refuses the repository, for example because it belongs to another user and is not a {@code safe.directory}.
     */
    public static Repository find(Git git, Path path) throws GitException {
        var found = GitDir.find(path);
        if (found == null) {
            return null;
        }
        var result = git.run(found.workTree(), "rev-parse", "--show-toplevel", "--absolute-git-dir");
        if (!result.ok()) {
            throw GitException.of(result);
        }
        var lines = result.out().split("\n");
        var workTree = Path.of(lines[0].strip()).toAbsolutePath().normalize();
        var gitDir = Path.of(lines[1].strip()).toAbsolutePath().normalize();
        return new Repository(git, GitDir.of(workTree, gitDir));
    }

    public Path workTree() {
        return dir.workTree();
    }

    /**
     * Another working tree of the repository, such as one added with {@code git worktree add}, read with the same git.
     */
    public Repository at(Path workTree) throws GitException {
        var found = find(git, workTree);
        if (found == null) {
            throw new GitException(workTree + " is not a git working tree", null);
        }
        return found;
    }

    public GitDir dir() {
        return dir;
    }

    /**
     * The absolute path of a file given relative to the working tree.
     */
    public Path file(String path) {
        return dir.workTree().resolve(path);
    }

    /**
     * A file's path relative to the working tree, with '/' between names, as git takes it.
     */
    public String relative(Path file) {
        var relative = dir.workTree().relativize(file.toAbsolutePath().normalize());
        return relative.toString().replace(file.getFileSystem().getSeparator(), "/");
    }

    // ---- reading ------------------------------------------------------------------------------------------------

    public Status status() throws GitException {
        return status(true);
    }

    /**
     * The status, with the paths git ignores only when {@code withIgnored}: without them git need not look into ignored
     * folders, which is quicker when all that is wanted is the changed files.
     */
    public Status status(boolean withIgnored) throws GitException {
        var args = new ArrayList<>(List.of("status", "--porcelain=v2", "--branch", "-z", "--untracked-files=all"));
        if (withIgnored) {
            // An ignored folder is listed once, not each file in it.
            args.add("--ignored=matching");
        }
        var result = Git.checked(reader.run(dir.workTree(), args.toArray(String[]::new)));
        return GitOutput.status(result.output(), dir.operation());
    }

    /**
     * Brings the index's record of each file's size and times up to date where the file has not changed, taking the
     * index's lock, as a plain {@code git status} in a terminal does. Reading the status leaves the index as it is (see
     * the constructor), so a working tree whose files were touched without being changed (by a checkout, a build, a
     * copy) has git read them all again at every status until something writes the index. It does nothing when the
     * index is locked by a command running at the same moment, and its exit code, which says whether files have
     * changed, is not looked at.
     */
    public void refreshIndex() throws GitException {
        git.run(dir.workTree(), "update-index", "-q", "--refresh");
    }

    /**
     * The local branches, then the remote-tracking ones.
     */
    public List<Branch> branches() throws GitException {
        var remotes = new HashSet<>(remotes());
        var result = check(
            "for-each-ref",
            "--format=" + GitOutput.BRANCH_FORMAT,
            "--sort=refname",
            "refs/heads",
            "refs/remotes"
        );
        return GitOutput.branches(result.out(), remotes);
    }

    public List<String> remotes() throws GitException {
        return check("remote").out().lines().filter(line -> !line.isBlank()).toList();
    }

    /**
     * The remote that pushes and pull requests use: the only one, else "origin", else the first; null when there are
     * none.
     */
    public String defaultRemote() throws GitException {
        var remotes = remotes();
        if (remotes.isEmpty()) {
            return null;
        }
        if ((remotes.size() == 1) || !remotes.contains("origin")) {
            return remotes.getFirst();
        }
        return "origin";
    }

    public String remoteUrl(String remote) throws GitException {
        return check("remote", "get-url", remote).line();
    }

    /**
     * Up to {@code max} commits reachable from {@code revisions} (HEAD when empty), newest first, optionally only
     * those that touch {@code path}.
     */
    public List<Commit> log(List<String> revisions, int max, String path) throws GitException {
        var args = new ArrayList<>(List.of(
            "log",
            "--no-show-signature",
            "--format=" + GitOutput.LOG_FORMAT,
            "--max-count=" + max
        ));
        args.addAll(revisions);
        args.add("--");
        if (path != null) {
            args.add(path);
        }
        var result = git.run(dir.workTree(), null, Git.LOCAL_TIMEOUT, args);
        if (!result.ok()) {
            if (resolve("HEAD") == null) {
                return List.of();
            }
            throw GitException.of(result);
        }
        return GitOutput.log(result.out());
    }

    /**
     * Who last changed each line of a file, in the file's order. With {@code contents}, the lines are those of that
     * text rather than of the file on disk, so a file with unsaved edits can be annotated: its edited lines come back
     * not committed. Empty when nothing of the file is committed yet (a new file, or a repository without commits).
     */
    public List<BlameLine> blame(String path, String contents) throws GitException {
        var args = new ArrayList<>(List.of("blame", "--porcelain"));
        if (contents != null) {
            args.addAll(List.of("--contents", "-"));
        }
        args.addAll(List.of("--", path));
        var result = git.run(dir.workTree(), contents, Git.LOCAL_TIMEOUT, args);
        if (!result.ok()) {
            if (!git.run(dir.workTree(), "cat-file", "-e", "HEAD:" + path).ok()) {
                return List.of();
            }
            throw GitException.of(result);
        }
        return GitOutput.blame(result.output());
    }

    /**
     * The files a commit changed: against its first parent, or everything for a root commit.
     */
    public List<ChangedFile> changes(Commit commit) throws GitException {
        if (commit.parents().isEmpty()) {
            var result = check("diff-tree", "-r", "-M", "--root", "--no-commit-id", "--name-status", "-z", commit.id());
            return GitOutput.nameStatus(result.output());
        }
        return changes(commit.parents().getFirst(), commit.id());
    }

    /**
     * The files that differ between two commits, or between a commit and the working tree when {@code to} is null
     * (files git does not track left out).
     */
    public List<ChangedFile> changes(String from, String to) throws GitException {
        var args = new ArrayList<>(List.of("diff", "--no-ext-diff", "--name-status", "-z", "-M", from));
        if (to != null) {
            args.add(to);
        }
        args.add("--");
        return GitOutput.nameStatus(check(args).output());
    }

    /**
     * The files that differ between a commit and the working tree, files git does not track yet among them (as added,
     * "A"); ignored files are left out.
     */
    public List<ChangedFile> changesSince(String from) throws GitException {
        var files = new ArrayList<>(changes(from, null));
        var untracked = check("ls-files", "--others", "--exclude-standard", "-z").output();
        for (var path : GitOutput.nulSeparated(untracked)) {
            files.add(new ChangedFile('A', path, null));
        }
        return files;
    }

    /**
     * The differences between a commit and the working tree in tracked files, as a patch; files git does not track
     * are not in it ({@link #changesSince} lists them).
     */
    public String patchSince(String from) throws GitException {
        return check("diff", "--no-color", "--no-ext-diff", from, "--").out();
    }

    /**
     * How many commits {@code to} has that {@code from} has not.
     */
    public int commitsBetween(String from, String to) throws GitException {
        return Integer.parseInt(check("rev-list", "--count", from + ".." + to, "--").line());
    }

    /**
     * Resolves a revision to a commit id; null when it names nothing.
     */
    public String resolve(String revision) throws GitException {
        var result = git.run(dir.workTree(), "rev-parse", "--verify", "--quiet", revision + "^{commit}");
        return result.ok() ? result.line() : null;
    }

    public String mergeBase(String a, String b) throws GitException {
        return check("merge-base", a, b).line();
    }

    public boolean isAncestor(String ancestor, String descendant) throws GitException {
        return git.run(dir.workTree(), "merge-base", "--is-ancestor", ancestor, descendant).ok();
    }

    /**
     * A file's content in a revision, or null when the file does not exist there. {@code revision} may also be an
     * index stage, ":1", ":2" or ":3". The content goes through the file's attribute filters, so line endings and
     * large-file pointers come out as they would in the working tree.
     */
    public byte[] show(String revision, String path) throws GitException {
        var object = revision + ":" + path;
        if (!git.run(dir.workTree(), "cat-file", "-e", object).ok()) {
            return null;
        }
        return check("cat-file", "--filters", object).output();
    }

    /**
     * The full message of a commit.
     */
    public String message(String revision) throws GitException {
        return check("log", "-1", "--no-show-signature", "--format=%B", revision, "--").out().strip();
    }

    /**
     * The message git has prepared for the next commit after a merge, squash merge, cherry-pick or revert, without
     * its comment lines; null when there is none.
     */
    public String preparedMessage() {
        var text = dir.read("MERGE_MSG");
        if (text == null) {
            text = dir.read("SQUASH_MSG");
        }
        if (text == null) {
            return null;
        }
        var kept = text.lines().filter(line -> !line.startsWith("#")).toList();
        return String.join("\n", kept).strip();
    }

    // ---- changes and commits ------------------------------------------------------------------------------------

    public void stage(List<String> paths) throws GitException {
        if (!paths.isEmpty()) {
            check(withPaths(List.of("add", "-A"), paths));
        }
    }

    /**
     * Stages every change in the working tree: new files, changed files and deleted ones.
     */
    public void stageAll() throws GitException {
        check("add", "--all");
    }

    public void unstage(List<String> paths) throws GitException {
        if (paths.isEmpty()) {
            return;
        }
        if (resolve("HEAD") == null) {
            check(withPaths(List.of("rm", "--cached", "-q", "-r"), paths));
        } else {
            check(withPaths(List.of("restore", "--staged"), paths));
        }
    }

    /**
     * Throws away the changes to files, staged and not: tracked files go back to HEAD, new files are deleted.
     */
    public void discard(List<FileStatus> files) throws GitException {
        var tracked = new ArrayList<String>();
        var added = new ArrayList<String>();
        var untracked = new ArrayList<String>();
        for (var file : files) {
            if (file.kind() == FileStatus.Kind.UNTRACKED) {
                untracked.add(file.path());
            } else if (file.isNew()) {
                added.add(file.path());
            } else {
                tracked.add(file.path());
                if (file.originalPath() != null) {
                    tracked.add(file.originalPath());
                }
            }
        }
        if (!tracked.isEmpty()) {
            check(withPaths(List.of("restore", "--source=HEAD", "--staged", "--worktree"), tracked));
        }
        if (!added.isEmpty()) {
            check(withPaths(List.of("rm", "--cached", "-q", "-f", "--ignore-unmatch"), added));
        }
        added.addAll(untracked);
        for (var path : added) {
            try {
                Files.deleteIfExists(file(path));
            } catch (IOException e) {
                throw new GitException("Cannot delete " + path + ": " + e.getMessage(), null);
            }
        }
    }

    /**
     * Commits what is staged, running the commit hooks and signing as configured. Returns the new commit's id.
     */
    public String commit(String message, boolean amend) throws GitException {
        var args = new ArrayList<>(List.of("commit", "--file=-"));
        if (amend) {
            args.add("--amend");
        }
        Git.checked(git.run(dir.workTree(), message, Git.LOCAL_TIMEOUT, args));
        return resolve("HEAD");
    }

    // ---- branches -----------------------------------------------------------------------------------------------

    /**
     * Checks out a local branch.
     */
    public void switchTo(String branch) throws GitException {
        check("switch", branch);
    }

    /**
     * Checks out a remote branch: switches to the local branch of the same name if there is one, else creates it to
     * track the remote one.
     */
    public void checkoutRemote(Branch remoteBranch) throws GitException {
        var local = remoteBranch.remoteBranch();
        if (resolve("refs/heads/" + local) != null) {
            check("switch", local);
        } else {
            check("switch", "--track", remoteBranch.name());
        }
    }

    public void checkoutDetached(String revision) throws GitException {
        check("switch", "--detach", revision);
    }

    /**
     * Creates a branch at {@code startPoint} (HEAD when null), checking it out if asked.
     */
    public void createBranch(String name, String startPoint, boolean checkout) throws GitException {
        check("check-ref-format", "--branch", name);
        var args = new ArrayList<>(checkout ? List.of("switch", "-c", name) : List.of("branch", name));
        if (startPoint != null) {
            args.add(startPoint);
        }
        check(args);
    }

    public void renameBranch(String from, String to) throws GitException {
        check("check-ref-format", "--branch", to);
        check("branch", "-m", from, to);
    }

    /**
     * Deletes a local branch; without {@code force}, git refuses if it has commits not merged anywhere.
     */
    public void deleteBranch(String name, boolean force) throws GitException {
        check("branch", force ? "-D" : "-d", name);
    }

    public void deleteRemoteBranch(Branch remoteBranch) throws GitException {
        network("push", remoteBranch.remote(), "--delete", remoteBranch.remoteBranch());
    }

    // ---- remotes ------------------------------------------------------------------------------------------------

    public String fetch() throws GitException {
        return output(network("fetch", "--all", "--prune"));
    }

    /**
     * Fetches one ref from a remote and returns the commit it named.
     */
    public String fetchRef(String remote, String ref) throws GitException {
        network("fetch", "--no-tags", remote, ref);
        return check("rev-parse", "FETCH_HEAD").line();
    }

    /**
     * Pulls the upstream branch into the current one, merging or rebasing as asked, whatever {@code pull.rebase}
     * says. A conflict stops it with a merge or rebase in progress.
     */
    public Outcome pull(boolean rebase) throws GitException {
        var mode = rebase ? "--rebase" : "--no-rebase";
        var args = rebase ? List.of("pull", mode) : List.of("pull", mode, "--ff", "--no-edit");
        return outcome(git.run(dir.workTree(), null, Git.NETWORK_TIMEOUT, args));
    }

    /**
     * Pushes the current branch. A branch with no upstream is pushed to the default remote under its own name and
     * starts tracking it. {@code force} overwrites the remote branch, but only if nobody else pushed to it since the
     * last fetch.
     */
    public String push(boolean force) throws GitException {
        var status = status();
        if (status.branch() == null) {
            throw new GitException("HEAD is detached: check out a branch to push", null);
        }
        var args = new ArrayList<String>();
        args.add("push");
        if (force) {
            args.add("--force-with-lease");
        }
        if (status.upstream() == null) {
            var remote = defaultRemote();
            if (remote == null) {
                throw new GitException("The repository has no remote to push to", null);
            }
            args.addAll(List.of("--set-upstream", remote, status.branch()));
        }
        return output(network(args.toArray(String[]::new)));
    }

    /**
     * Updates a local branch that is not checked out from its upstream branch, as IntelliJ's Update does: fetches the
     * upstream branch, then moves the branch to it. That only fast-forwards: a branch with commits the upstream does
     * not have is left as it is, and so is one checked out in another worktree. Returns how many commits it brought in, 0
     * when the branch was up to date.
     */
    public int updateBranch(Branch branch) throws GitException {
        if (branch.isRemote() || branch.current()) {
            throw new GitException("Only a local branch that is not checked out is updated this way", null);
        }
        if (branch.worktree() != null) {
            throw new GitException(branch.name() + " is checked out in " + branch.worktree() + ": update it there", null);
        }
        if ((branch.upstream() == null) || branch.upstreamGone()) {
            throw new GitException(branch.name() + " tracks no remote branch to update from", null);
        }
        var remote = remoteOf(branch.upstream());
        if (remote == null) {
            throw new GitException(branch.name() + " tracks " + branch.upstream() + ", which is not a remote's branch", null);
        }
        var remoteBranch = branch.upstream().substring(remote.length() + 1);
        network("fetch", remote, "+refs/heads/" + remoteBranch + ":refs/remotes/" + branch.upstream());
        var before = resolve("refs/heads/" + branch.name());
        var after = resolve("refs/remotes/" + branch.upstream());
        if ((before == null) || (after == null)) {
            throw new GitException(branch.name() + " or " + branch.upstream() + " is gone", null);
        }
        if (before.equals(after) || isAncestor(after, before)) {
            return 0;
        }
        if (!isAncestor(before, after)) {
            throw new GitException(
                branch.name() + " has commits that " + branch.upstream() + " does not: check it out to merge or rebase them",
                null
            );
        }
        var count = Integer.parseInt(check("rev-list", "--count", before + ".." + after).line());
        check("fetch", ".", "refs/remotes/" + branch.upstream() + ":refs/heads/" + branch.name());
        return count;
    }

    /**
     * What pushing the current branch would send ({@link Outgoing}): to its upstream when it has one, else to the
     * default remote under its own name. The commits listed are those the remote's branches do not have, at most
     * {@code max}; the files are those they change, from where the branch left the remote's history.
     */
    public Outgoing outgoing(int max) throws GitException {
        var status = status();
        if (status.branch() == null) {
            throw new GitException("HEAD is detached: check out a branch to push", null);
        }
        var head = resolve("HEAD");
        if (head == null) {
            throw new GitException(status.branch() + " has no commits to push yet", null);
        }
        var upstream = status.upstream();
        var remote = (upstream == null) ? defaultRemote() : remoteOf(upstream);
        if (remote == null) {
            throw new GitException("The repository has no remote to push to", null);
        }
        var remoteBranch = (upstream == null) ? status.branch() : upstream.substring(remote.length() + 1);
        var exists = resolve(remote + "/" + remoteBranch) != null;
        var range = exists ? List.of(remote + "/" + remoteBranch + "..HEAD") : List.of("HEAD", "--not", "--remotes=" + remote);
        var commits = log(range, max + 1, null);
        var more = commits.size() > max;
        if (more) {
            commits = commits.subList(0, max);
        }
        String base = null;
        if (exists) {
            var found = git.run(dir.workTree(), "merge-base", remote + "/" + remoteBranch, "HEAD");
            base = found.ok() ? found.line() : null;
        } else if (commits.isEmpty()) {
            base = head;
        } else if (!more && !commits.getLast().parents().isEmpty()) {
            base = commits.getLast().parents().getFirst();
        } else if (!more) {
            base = emptyTree();
        }
        var files = (base == null) ? List.<ChangedFile>of() : changes(base, head);
        var behind = exists ? status.behind() : 0;
        return new Outgoing(status.branch(), head, remote, remoteBranch, upstream != null, exists, commits, more, behind, base, files);
    }

    /**
     * Pushes what {@link #outgoing} found, and only that: its commit, to its remote branch, setting that as the
     * upstream when the branch has none. Refused when the branch is no longer at that commit, as then something else
     * would be pushed. {@code force} overwrites the remote branch, but only if nobody else pushed to it since the last
     * fetch.
     */
    public String push(Outgoing outgoing, boolean force) throws GitException {
        if (!outgoing.branch().equals(status().branch()) || !outgoing.head().equals(resolve("HEAD"))) {
            throw new GitException(outgoing.branch() + " changed since the commits to push were listed: push again to see them", null);
        }
        var args = new ArrayList<String>();
        args.add("push");
        if (force) {
            args.add("--force-with-lease");
        }
        args.addAll(List.of(outgoing.remote(), outgoing.head() + ":refs/heads/" + outgoing.remoteBranch()));
        var pushed = output(network(args.toArray(String[]::new)));
        if (!outgoing.tracked()) {
            // --set-upstream does nothing when what is pushed is a commit rather than a branch.
            check("branch", "--set-upstream-to=" + outgoing.target(), outgoing.branch());
        }
        return pushed;
    }

    /**
     * The remote a remote-tracking branch such as {@code origin/main} belongs to: the longest remote name it starts
     * with, as a remote's name may hold a slash; null when none does.
     */
    private String remoteOf(String trackingBranch) throws GitException {
        String found = null;
        for (var remote : remotes()) {
            if (trackingBranch.startsWith(remote + "/") && ((found == null) || (remote.length() > found.length()))) {
                found = remote;
            }
        }
        return found;
    }

    /**
     * The id of the empty tree, to compare a first commit with, in the repository's hash.
     */
    private String emptyTree() throws GitException {
        return Git.checked(git.run(dir.workTree(), "", Git.LOCAL_TIMEOUT, List.of("hash-object", "-t", "tree", "--stdin"))).line();
    }

    // ---- merging --------------------------------------------------------------------------------------------------

    /**
     * Merges a branch into the current one. A squash merge stages the combined changes and leaves them to be
     * committed, with git's prepared message.
     */
    public Outcome merge(String branch, MergeMode mode) throws GitException {
        var args = switch (mode) {
            case DEFAULT -> List.of("merge", "--no-edit", branch);
            case NO_FF -> List.of("merge", "--no-ff", "--no-edit", branch);
            case FF_ONLY -> List.of("merge", "--ff-only", branch);
            case SQUASH -> List.of("merge", "--squash", branch);
        };
        return outcome(git.run(dir.workTree(), null, Git.LOCAL_TIMEOUT, args));
    }

    /**
     * Replays the current branch's commits on top of {@code onto}.
     */
    public Outcome rebase(String onto) throws GitException {
        return outcome(git.run(dir.workTree(), "rebase", onto));
    }

    public Outcome cherryPick(Commit commit) throws GitException {
        var args = new ArrayList<>(List.of("cherry-pick"));
        if (commit.isMerge()) {
            args.addAll(List.of("-m", "1"));
        }
        args.add(commit.id());
        return outcome(git.run(dir.workTree(), null, Git.LOCAL_TIMEOUT, args));
    }

    public Outcome revert(Commit commit) throws GitException {
        var args = new ArrayList<>(List.of("revert", "--no-edit"));
        if (commit.isMerge()) {
            args.addAll(List.of("-m", "1"));
        }
        args.add(commit.id());
        return outcome(git.run(dir.workTree(), null, Git.LOCAL_TIMEOUT, args));
    }

    public void reset(String revision, ResetMode mode) throws GitException {
        check("reset", "-q", mode.option(), revision);
    }

    /**
     * Joins the commits from {@code from} to {@code to}, oldest and newest, both on the current branch, into one
     * commit with {@code message}. The squashed commit has {@code to}'s files and {@code from}'s parent; commits after
     * {@code to} are then replayed onto it, which can stop on conflicts like any rebase. Uncommitted changes are kept.
     */
    public Outcome squash(String from, String to, String message) throws GitException {
        var head = resolve("HEAD");
        var first = resolve(from);
        var last = resolve(to);
        if ((head == null) || (first == null) || (last == null)) {
            throw new GitException("Cannot find the commits to squash", null);
        }
        if (!isAncestor(first, last) || !isAncestor(last, head)) {
            throw new GitException("The commits to squash must be a range of the current branch's history", null);
        }
        if (first.equals(last)) {
            throw new GitException("Choose at least two commits to squash", null);
        }
        if (dir.operation() != Operation.NONE) {
            throw new GitException("Finish the " + dir.operation().command() + " in progress first", null);
        }
        var args = new ArrayList<>(List.of("commit-tree", last + "^{tree}"));
        var parents = parents(first);
        if (!parents.isEmpty()) {
            args.addAll(List.of("-p", parents.getFirst()));
        }
        args.addAll(List.of("-F", "-"));
        var squashed = Git.checked(git.run(dir.workTree(), message, Git.LOCAL_TIMEOUT, args)).line();
        if (last.equals(head)) {
            check("reset", "-q", "--soft", squashed);
            return new Outcome(false, "Squashed into " + squashed.substring(0, 8));
        }
        var rebase = new ArrayList<>(List.of("rebase", "--rebase-merges", "--autostash", "--onto", squashed, last));
        var branch = dir.head().branch();
        if (branch != null) {
            rebase.add(branch);
        }
        return outcome(git.run(dir.workTree(), null, Git.LOCAL_TIMEOUT, rebase));
    }

    /**
     * The messages of the commits from {@code from} to {@code to}, oldest first, as the starting message of a
     * squash.
     */
    public String squashMessage(String from, String to) throws GitException {
        var range = parents(resolve(from)).isEmpty() ? to : from + "^.." + to;
        var output = check("log", "--reverse", "--no-show-signature", "--format=%B%x1e", range, "--").out();
        var messages = new ArrayList<String>();
        for (var message : output.split(GitOutput.RECORD)) {
            if (!message.isBlank()) {
                messages.add(message.strip());
            }
        }
        return String.join("\n\n", messages);
    }

    private List<String> parents(String commit) throws GitException {
        var line = check("rev-list", "--parents", "-n", "1", commit).line();
        var ids = List.of(line.split(" "));
        return ids.subList(1, ids.size());
    }

    // ---- operations in progress and conflicts --------------------------------------------------------------------

    public Operation operation() {
        return dir.operation();
    }

    /**
     * Continues the operation in progress after its conflicts were resolved, with git's prepared commit message.
     */
    public Outcome continueOperation() throws GitException {
        return step("--continue");
    }

    public void abortOperation() throws GitException {
        Git.checked(stepResult("--abort"));
    }

    /**
     * Skips the commit the operation stopped on.
     */
    public Outcome skipStep() throws GitException {
        return step("--skip");
    }

    private Outcome step(String option) throws GitException {
        return outcome(stepResult(option));
    }

    private Git.Result stepResult(String option) throws GitException {
        var operation = dir.operation();
        if (operation == Operation.NONE) {
            throw new GitException("No merge, rebase, cherry-pick or revert is in progress", null);
        }
        return git.run(dir.workTree(), operation.command(), option);
    }

    /**
     * The versions git keeps of a conflicted file.
     */
    public ConflictVersions conflictVersions(String path) throws GitException {
        return new ConflictVersions(path, show(":1", path), show(":2", path), show(":3", path));
    }

    /**
     * Names the two sides of the conflicts left by the operation in progress.
     */
    public ConflictLabels conflictLabels() throws GitException {
        var branch = dir.head().branch();
        var current = (branch == null) ? "HEAD" : branch;
        return switch (dir.operation()) {
            case MERGING -> new ConflictLabels("Ours (" + current + ")", "Theirs (" + mergedName() + ")");
            case REBASING, APPLYING_PATCHES -> new ConflictLabels(
                "Upstream (" + rebaseOnto() + ")",
                "Yours (" + describe("REBASE_HEAD") + ")"
            );
            case CHERRY_PICKING -> new ConflictLabels("Ours (" + current + ")", "Cherry-picked (" + describe("CHERRY_PICK_HEAD") + ")");
            case REVERTING -> new ConflictLabels("Ours (" + current + ")", "Revert of (" + describe("REVERT_HEAD") + ")");
            case NONE -> new ConflictLabels("Ours (" + current + ")", "Theirs (incoming changes)");
        };
    }

    /**
     * What a merge is merging, from git's prepared message, else MERGE_HEAD's id. The message names a branch
     * ("Merge branch 'x'"), and after a pull also the repository it came from ("Merge branch 'x' of URL"), which is
     * shown as the remote branch ("origin/x") when the URL is one of the remotes'.
     */
    private String mergedName() throws GitException {
        var message = dir.read("MERGE_MSG");
        if (message != null) {
            var firstLine = message.lines().findFirst().orElse("");
            var open = firstLine.indexOf('\'');
            var close = firstLine.indexOf('\'', open + 1);
            if ((open >= 0) && (close > open)) {
                var branch = firstLine.substring(open + 1, close);
                var rest = firstLine.substring(close + 1);
                if (!rest.startsWith(" of ")) {
                    return branch;
                }
                var url = rest.substring(" of ".length()).strip();
                for (var remote : remotes()) {
                    if (sameUrl(remoteUrl(remote), url)) {
                        return remote + "/" + branch;
                    }
                }
                return branch + " of " + url;
            }
        }
        return describe("MERGE_HEAD");
    }

    /**
     * Compares remote URLs as git writes them in merge messages, which drop a trailing ".git" and "/".
     */
    private static boolean sameUrl(String a, String b) {
        return trimUrl(a).equals(trimUrl(b));
    }

    private static String trimUrl(String url) {
        var trimmed = url.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.endsWith(".git") ? trimmed.substring(0, trimmed.length() - 4) : trimmed;
    }

    private String rebaseOnto() throws GitException {
        for (var folder : List.of("rebase-merge", "rebase-apply")) {
            var onto = dir.read(folder + "/onto");
            if (onto != null) {
                return describe(onto.strip());
            }
        }
        return "upstream";
    }

    /**
     * A commit's short id and subject.
     */
    private String describe(String revision) throws GitException {
        var result = git.run(dir.workTree(), "log", "-1", "--no-show-signature", "--format=%h %s", revision, "--");
        return result.ok() ? result.line() : revision;
    }

    /**
     * Marks conflicted files as resolved, with their working tree content (or their deletion).
     */
    public void markResolved(List<String> paths) throws GitException {
        stage(paths);
    }

    /**
     * Resolves a conflicted file by taking one side whole: ours (stage 2) or theirs (stage 3). When that side deleted
     * the file, the file is deleted.
     */
    public void acceptSide(String path, boolean ours) throws GitException {
        var stage = ours ? ":2" : ":3";
        if (git.run(dir.workTree(), "cat-file", "-e", stage + ":" + path).ok()) {
            check("checkout", ours ? "--ours" : "--theirs", "--", path);
            check("add", "--", path);
        } else {
            check("rm", "-q", "-f", "--ignore-unmatch", "--", path);
        }
    }

    // ---- stashes ------------------------------------------------------------------------------------------------

    public List<Stash> stashes() throws GitException {
        var result = git.run(dir.workTree(), "stash", "list", "--format=" + GitOutput.STASH_FORMAT);
        return result.ok() ? GitOutput.stashes(result.out()) : List.of();
    }

    /**
     * Stashes the uncommitted changes, with new files too if asked. Returns false when there was nothing to stash.
     */
    public boolean stash(String message, boolean includeUntracked) throws GitException {
        var before = stashes().size();
        var args = new ArrayList<>(List.of("stash", "push"));
        if (includeUntracked) {
            args.add("--include-untracked");
        }
        if ((message != null) && !message.isBlank()) {
            args.addAll(List.of("-m", message));
        }
        check(args);
        return stashes().size() > before;
    }

    /**
     * Applies a stash, dropping it afterwards if {@code pop} and it applied without conflicts.
     */
    public Outcome unstash(Stash stash, boolean pop) throws GitException {
        return outcome(git.run(dir.workTree(), "stash", pop ? "pop" : "apply", stash.ref()));
    }

    public void dropStash(Stash stash) throws GitException {
        check("stash", "drop", stash.ref());
    }

    // ---- worktrees ----------------------------------------------------------------------------------------------

    public List<Worktree> worktrees() throws GitException {
        return GitOutput.worktrees(check("worktree", "list", "--porcelain").out());
    }

    /**
     * Adds a working tree at {@code path} with {@code branch} checked out; when {@code create}, the branch is new and
     * starts at {@code startPoint} (HEAD when null).
     */
    public void addWorktree(Path path, String branch, boolean create, String startPoint) throws GitException {
        var args = new ArrayList<>(List.of("worktree", "add"));
        if (create) {
            check("check-ref-format", "--branch", branch);
            args.addAll(List.of("-b", branch, path.toString()));
            if (startPoint != null) {
                args.add(startPoint);
            }
        } else {
            args.addAll(List.of(path.toString(), branch));
        }
        check(args);
    }

    /**
     * Removes a working tree; without {@code force}, git refuses if it has uncommitted changes.
     */
    public void removeWorktree(Path path, boolean force) throws GitException {
        var args = new ArrayList<>(List.of("worktree", "remove"));
        if (force) {
            args.add("--force");
        }
        args.add(path.toString());
        check(args);
    }

    /**
     * Forgets working trees whose folders were deleted.
     */
    public void pruneWorktrees() throws GitException {
        check("worktree", "prune");
    }

    // ---- running --------------------------------------------------------------------------------------------------

    /**
     * Ends a command that may stop on conflicts: a failure that left unmerged files is a conflict, not an error.
     */
    private Outcome outcome(Git.Result result) throws GitException {
        var text = output(result);
        if (result.ok()) {
            return new Outcome(!status().conflicts().isEmpty(), text);
        }
        if (!status().conflicts().isEmpty()) {
            return new Outcome(true, text);
        }
        throw GitException.of(result);
    }

    private static String output(Git.Result result) {
        return (result.out() + "\n" + result.errors()).strip();
    }

    private Git.Result check(String... args) throws GitException {
        return git.check(dir.workTree(), args);
    }

    private Git.Result check(List<String> args) throws GitException {
        return Git.checked(git.run(dir.workTree(), null, Git.LOCAL_TIMEOUT, args));
    }

    private Git.Result network(String... args) throws GitException {
        return Git.checked(git.run(dir.workTree(), null, Git.NETWORK_TIMEOUT, List.of(args)));
    }

    private static List<String> withPaths(List<String> command, List<String> paths) {
        var args = new ArrayList<>(command);
        args.add("--");
        args.addAll(paths);
        return args;
    }
}
