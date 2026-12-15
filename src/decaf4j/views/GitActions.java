package decaf4j.views;

import decaf4j.controllers.GitController;
import decaf4j.git.Branch;
import decaf4j.git.ChangedFile;
import decaf4j.git.Commit;
import decaf4j.git.FileStatus;
import decaf4j.git.GitException;
import decaf4j.git.GitHub;
import decaf4j.git.MergeMode;
import decaf4j.git.Operation;
import decaf4j.git.Outgoing;
import decaf4j.git.PullRequest;
import decaf4j.git.Repository;
import decaf4j.git.ResetMode;
import decaf4j.git.Stash;
import decaf4j.git.Status;
import decaf4j.git.Worktree;
import decaf4j.models.Document;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Everything the window can do with git, each with the questions it needs to ask first. The menu, the git panel, the
 * branch popup and the conflicts window all call these, so each action behaves the same wherever it is started.
 */
final class GitActions {

    private static final Document.Text EMPTY = new Document.Text("", StandardCharsets.UTF_8, false);

    /**
     * The most commits the Push dialog lists.
     */
    private static final int MAX_PUSHED_LISTED = 1000;

    private final IdeFrame frame;
    private final GitController git;
    private ConflictsWindow conflicts;
    private PushDialog pushDialog;

    GitActions(IdeFrame frame, GitController git) {
        this.frame = frame;
        this.git = git;
    }

    GitController controller() {
        return git;
    }

    Status status() {
        return git.status();
    }

    /**
     * Passes a new status to the windows that show one.
     */
    void statusChanged(Status status) {
        if ((conflicts != null) && conflicts.isDisplayable()) {
            conflicts.update(status);
        }
    }

    // ---- changes and commits ------------------------------------------------------------------------------------

    void stage(List<FileStatus> files) {
        git.run("Stage " + count(files.size(), "file"), repo -> {
            repo.stage(paths(files));
            return null;
        }, null);
    }

    void unstage(List<FileStatus> files) {
        git.run("Unstage " + count(files.size(), "file"), repo -> {
            repo.unstage(paths(files));
            return null;
        }, null);
    }

    /**
     * Whether a file is in the repository's working tree.
     */
    boolean inRepository(Path file) {
        var repo = git.repository();
        return (repo != null) && !repo.relative(file).startsWith("../");
    }

    /**
     * A file's change in the status shown: staged, or not yet (a new file's too); null when it has none.
     */
    FileStatus change(Path file, boolean staged) {
        var status = status();
        var repo = git.repository();
        if ((status == null) || (repo == null)) {
            return null;
        }
        var path = repo.relative(file);
        var changes = staged ? status.staged() : status.unstaged();
        return changes.stream().filter(each -> each.path().equals(path)).findFirst().orElse(null);
    }

    void discard(List<FileStatus> files) {
        var what = (files.size() == 1) ? files.getFirst().path() : count(files.size(), "file");
        if (!confirm("Discard Changes", "Discard all changes to " + what + "?\nNew files are deleted. This cannot be undone.")) {
            return;
        }
        git.run("Discard changes", repo -> {
            repo.discard(files);
            return null;
        }, null);
    }

    /**
     * Shows a changed file's diff: for a staged change HEAD against the index, otherwise the index against the file.
     */
    void showChange(FileStatus file, boolean staged) {
        showChange(List.of(file), file, staged);
    }

    /**
     * Shows the diff of {@code file}, one of {@code files} (the staged changes or those not staged), in a window that
     * steps on through the others' diffs.
     */
    void showChange(List<FileStatus> files, FileStatus file, boolean staged) {
        if (file.isConflicted()) {
            showConflicts();
            return;
        }
        // A conflict is resolved in the merge window, not stepped through.
        var stepped = files.stream().filter(each -> !each.isConflicted()).toList();
        var index = Math.max(0, stepped.indexOf(file));
        var list = stepped.isEmpty() ? List.of(file) : stepped;
        showDiffs(null, list, index, each -> fileName(each.path()), (repo, each) -> readChange(repo, each, staged));
    }

    private static Pair readChange(Repository repo, FileStatus file, boolean staged) throws GitException {
        if (staged) {
            var before = (file.originalPath() != null) ? file.originalPath() : file.path();
            return new Revisions(version(repo, "HEAD", before, "HEAD"), version(repo, "", file.path(), "Staged"));
        }
        var untracked = file.kind() == FileStatus.Kind.UNTRACKED;
        var left = untracked ? empty(repo, file.path(), "New file") : version(repo, "", file.path(), "Staged");
        return new AgainstWorkingTree(left, repo.file(file.path()));
    }

    /**
     * The two versions of a file to compare, as read from git off the event dispatch thread.
     */
    private sealed interface Pair permits Revisions, AgainstWorkingTree {
    }

    /**
     * Two versions read from git, both read-only.
     */
    private value record Revisions(Version left, Version right) implements Pair {
    }

    /**
     * A version of a file to compare with the file in the working tree, which can be edited in the diff.
     */
    private value record AgainstWorkingTree(Version left, Path file) implements Pair {
    }

    /**
     * Reads one of a list of files' versions from git.
     */
    private interface PairReader<T> {
        Pair read(Repository repo, T file) throws GitException;
    }

    /**
     * Opens the diff of the file at {@code index} of {@code files}, read from {@code in} (the project's repository when
     * null), in a window that steps on to the others.
     */
    private <T> void showDiffs(Repository in, List<T> files, int index, Function<T, String> name, PairReader<T> reader) {
        var names = files.stream().map(name).toList();
        var list = new DiffFrame.FileList() {
            @Override
            public List<String> names() {
                return names;
            }

            @Override
            public void read(int at, Consumer<DiffFrame.Sides> shown) {
                readFrom(in, repo -> reader.read(repo, files.get(at)), pair -> shown.accept(sides(pair)));
            }
        };
        list.read(index, first -> new DiffFrame(first, (files.size() > 1) ? list : null, index).setVisible(true));
    }

    /**
     * The sides to show, made on the event dispatch thread: a working tree file is edited in its editor tab.
     */
    private DiffFrame.Sides sides(Pair pair) {
        return switch (pair) {
            case Revisions(var left, var right) -> new DiffFrame.Sides(new DiffFrame.Fixed(left), new DiffFrame.Fixed(right));
            case AgainstWorkingTree(var left, var file) -> {
                yield new DiffFrame.Sides(new DiffFrame.Fixed(left), frame.diffSide("Working tree", file));
            }
        };
    }

    private static String fileName(String path) {
        var slash = path.lastIndexOf('/');
        return (slash < 0) ? path : path.substring(slash + 1);
    }

    /**
     * Commits the staged changes, optionally amending the last commit and then showing the Push dialog. With nothing
     * staged it offers to commit every change.
     */
    void commit(String message, boolean amend, boolean push, Runnable committed) {
        var status = git.status();
        if (status == null) {
            return;
        }
        if (message.isBlank()) {
            error("Commit", "Write a commit message first.");
            return;
        }
        if (!status.conflicts().isEmpty()) {
            error("Commit", "Resolve the conflicts first.");
            return;
        }
        if (!frame.saveAllFor("committing")) {
            return;
        }
        var stageAll = false;
        if (status.staged().isEmpty() && !amend && (status.operation() == Operation.NONE)) {
            var changed = status.unstaged().size();
            if (changed == 0) {
                error("Commit", "There are no changes to commit.");
                return;
            }
            var question = "Nothing is staged. Stage all " + count(changed, "changed file") + ", new ones included, and commit them?";
            if (!confirm("Commit", question)) {
                return;
            }
            stageAll = true;
        }
        var all = stageAll;
        git.run(amend ? "Amend commit" : "Commit", repo -> {
            if (all) {
                repo.stage(paths(repo.status().unstaged()));
            }
            return repo.commit(message, amend);
        }, id -> {
            committed.run();
            frame.showMessage("Committed " + id.substring(0, 8));
            if (push) {
                push(false);
            }
        });
    }

    // ---- remotes ------------------------------------------------------------------------------------------------

    void pull(boolean rebase) {
        if (!frame.saveAllFor("pulling")) {
            return;
        }
        git.run(rebase ? "Pull with rebase" : "Pull", repo -> repo.pull(rebase), null);
    }

    /**
     * Shows what pushing the current branch sends in the Push dialog, which pushes it; {@code force} makes Force Push
     * its default button. A dialog already open comes to the front.
     */
    void push(boolean force) {
        if ((pushDialog != null) && pushDialog.isDisplayable()) {
            pushDialog.toFront();
            return;
        }
        git.read(repo -> repo.outgoing(MAX_PUSHED_LISTED), outgoing -> {
            pushDialog = new PushDialog(frame, this, outgoing, force);
            pushDialog.setVisible(true);
        });
    }

    /**
     * Pushes exactly what the Push dialog listed, which asked before a force push, and says what went where.
     */
    void push(Outgoing outgoing, boolean force) {
        var count = outgoing.commits().size();
        var what = outgoing.more() ? "more than " + count(count, "commit") : count(count, "commit");
        git.run(
            force ? "Force push" : "Push",
            repo -> repo.push(outgoing, force),
            _ -> frame.showMessage("Pushed " + ((count == 0) ? outgoing.branch() : what) + " to " + outgoing.target())
        );
    }

    /**
     * The Push dialog open, for tests; null when none is.
     */
    PushDialog pushDialog() {
        return ((pushDialog != null) && pushDialog.isDisplayable()) ? pushDialog : null;
    }

    /**
     * What updating branches did: a line for each branch updated or found up to date, and one for each left as it was,
     * saying why.
     */
    private value record Updated(List<String> done, List<String> failed) {
    }

    /**
     * Updates branches from their upstream branches, as IntelliJ's Update does: the current one by pulling (as
     * Ctrl+T does), the others by fetching and fast-forwarding them without checking them out. Each is updated even
     * when another could not be; the status bar says what came in, and a dialog why a branch was left as it was.
     */
    void update(List<Branch> branches) {
        var current = branches.stream().filter(Branch::current).findFirst().orElse(null);
        var others = branches.stream().filter(each -> !each.current() && !each.isRemote()).toList();
        if (!others.isEmpty()) {
            var what = (others.size() == 1) ? others.getFirst().name() : others.size() + " branches";
            git.run("Update " + what, repo -> {
                var done = new ArrayList<String>();
                var failed = new ArrayList<String>();
                for (var branch : others) {
                    try {
                        var count = repo.updateBranch(branch);
                        done.add((count == 0)
                            ? "Nothing new for " + branch.name() + " on " + branch.upstream()
                            : "Updated " + branch.name() + " with " + count(count, "commit") + " from " + branch.upstream());
                    } catch (GitException e) {
                        failed.add(branch.name() + ": " + e.getMessage());
                    }
                }
                return new Updated(done, failed);
            }, updated -> {
                if (!updated.done().isEmpty()) {
                    frame.showMessage(String.join("; ", updated.done()));
                }
                if (!updated.failed().isEmpty()) {
                    error("Update", String.join("\n", updated.failed()));
                }
            });
        }
        if (current != null) {
            pull(false);
        }
    }

    void fetch() {
        git.run("Fetch", Repository::fetch, null);
    }

    // ---- branches -----------------------------------------------------------------------------------------------

    void checkout(Branch branch) {
        if (branch.current()) {
            return;
        }
        if ((branch.worktree() != null) && !branch.isRemote()) {
            var open = JOptionPane.showConfirmDialog(
                frame,
                branch.name() + " is checked out in another worktree:\n" + branch.worktree() + "\n\nOpen that worktree in a window?",
                "Checkout",
                JOptionPane.YES_NO_OPTION
            );
            if (open == JOptionPane.YES_OPTION) {
                IdeFrame.openWindow(Path.of(branch.worktree()));
            }
            return;
        }
        if (!frame.saveAllFor("checking out " + branch.name())) {
            return;
        }
        git.run("Checkout " + branch.name(), repo -> {
            if (branch.isRemote()) {
                repo.checkoutRemote(branch);
            } else {
                repo.switchTo(branch.name());
            }
            return null;
        }, null);
    }

    /**
     * Asks for a new branch's name and creates it at {@code startPoint} (HEAD when null).
     */
    void newBranch(String startPoint) {
        var name = new JTextField(24);
        var checkout = new JCheckBox("Check out the new branch", true);
        var from = (startPoint == null) ? "the current commit" : startPoint;
        var form = form(new Row("Name:", name), new Row("", checkout));
        if (!ask("New Branch from " + from, form, name) || name.getText().isBlank()) {
            return;
        }
        if (checkout.isSelected() && !frame.saveAllFor("checking out the new branch")) {
            return;
        }
        var branch = name.getText().strip();
        git.run("Create branch " + branch, repo -> {
            repo.createBranch(branch, startPoint, checkout.isSelected());
            return null;
        }, null);
    }

    void renameBranch(Branch branch) {
        var name = JOptionPane.showInputDialog(frame, "New name for " + branch.name() + ":", branch.name());
        if ((name == null) || name.isBlank() || name.strip().equals(branch.name())) {
            return;
        }
        git.run("Rename branch", repo -> {
            repo.renameBranch(branch.name(), name.strip());
            return null;
        }, null);
    }

    void deleteBranch(Branch branch) {
        if (branch.isRemote()) {
            deleteRemoteBranch(branch);
            return;
        }
        var choice = JOptionPane.showOptionDialog(
            frame,
            "Delete the branch " + branch.name() + "?",
            "Delete Branch",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            new Object[] {"Delete", "Delete Even If Not Merged", "Cancel"},
            "Delete"
        );
        if ((choice != 0) && (choice != 1)) {
            return;
        }
        git.run("Delete branch " + branch.name(), repo -> {
            repo.deleteBranch(branch.name(), choice == 1);
            return null;
        }, null);
    }

    void deleteRemoteBranch(Branch branch) {
        if (!confirm("Delete Remote Branch", "Delete " + branch.remoteBranch() + " on " + branch.remote() + "?\n"
            + "This changes the remote repository for everyone.")) {
            return;
        }
        git.run("Delete " + branch.name(), repo -> {
            repo.deleteRemoteBranch(branch);
            return null;
        }, null);
    }

    void merge(Branch branch) {
        merge(branch.name());
    }

    /**
     * Asks how, and merges a branch into the current one; conflicts open the merge window, as any operation's do.
     */
    void merge(String branch) {
        var status = git.status();
        var into = (status == null) ? "the current branch" : status.headName();
        var modes = new JComboBox<>(MergeMode.values());
        var form = form(new Row("How:", modes));
        if (!ask("Merge " + branch + " into " + into, form, modes) || !frame.saveAllFor("merging")) {
            return;
        }
        var mode = (MergeMode) modes.getSelectedItem();
        git.run("Merge " + branch, repo -> repo.merge(branch, mode), outcome -> {
            if ((mode == MergeMode.SQUASH) && !outcome.conflicted()) {
                frame.showGitPanel(GitPanel.CHANGES);
                frame.showMessage("The squashed changes are staged: review them and commit");
            }
        });
    }

    void rebaseOnto(Branch branch) {
        var status = git.status();
        var current = (status == null) ? "the current branch" : status.headName();
        if (!confirm("Rebase", "Replay the commits of " + current + " on top of " + branch.name() + "?\n"
            + "This rewrites them; if they were pushed, pushing again needs a force push.")
            || !frame.saveAllFor("rebasing")) {
            return;
        }
        git.run("Rebase onto " + branch.name(), repo -> repo.rebase(branch.name()), null);
    }

    void compareWithCurrent(Branch branch) {
        git.read(repo -> repo.changes("HEAD", branch.commit()), files -> new ChangesWindow(
            "HEAD ↔ " + branch.name(),
            this,
            files,
            "HEAD",
            branch.commit(),
            "HEAD",
            branch.name()
        ).setVisible(true));
    }

    // ---- commits ------------------------------------------------------------------------------------------------

    /**
     * What the Commit tab shows of a commit: its files and its whole message.
     */
    private value record CommitDetails(List<ChangedFile> files, String message) {
    }

    /**
     * Shows a commit's changed files in the git panel at the bottom of the window, rather than in a window of their
     * own.
     */
    void showCommitInPanel(Commit commit) {
        git.read(repo -> new CommitDetails(repo.changes(commit), repo.message(commit.id())), details -> {
            frame.showCommitInPanel(commit, details.message(), details.files());
        });
    }

    void showCommit(Commit commit) {
        git.read(repo -> repo.changes(commit), files -> {
            var parent = commit.parents().isEmpty() ? null : commit.parents().getFirst();
            new ChangesWindow(
                commit.shortId() + " " + commit.subject(),
                this,
                files,
                parent,
                commit.id(),
                (parent == null) ? "Empty" : "Parent",
                commit.shortId()
            ).setVisible(true);
        });
    }

    void checkoutCommit(Commit commit) {
        if (!confirm("Checkout Commit", "Check out " + commit.shortId() + " without a branch (detached HEAD)?\n"
            + "Create a branch there if you mean to commit.")
            || !frame.saveAllFor("checking out")) {
            return;
        }
        git.run("Checkout " + commit.shortId(), repo -> {
            repo.checkoutDetached(commit.id());
            return null;
        }, null);
    }

    void cherryPick(Commit commit) {
        if (frame.saveAllFor("cherry-picking")) {
            git.run("Cherry-pick " + commit.shortId(), repo -> repo.cherryPick(commit), null);
        }
    }

    void revert(Commit commit) {
        if (confirm("Revert", "Create a commit that undoes " + commit.shortId() + " \"" + commit.subject() + "\"?")
            && frame.saveAllFor("reverting")) {
            git.run("Revert " + commit.shortId(), repo -> repo.revert(commit), null);
        }
    }

    void reset(Commit commit, ResetMode mode) {
        var what = switch (mode) {
            case SOFT -> "Changes after it stay staged.";
            case MIXED -> "Changes after it stay in your files, unstaged.";
            case HARD -> "Changes after it and all uncommitted changes are LOST.";
        };
        if (!confirm("Reset", "Move the current branch to " + commit.shortId() + "?\n" + what)
            || ((mode == ResetMode.HARD) && !frame.saveAllFor("resetting"))) {
            return;
        }
        git.run("Reset to " + commit.shortId(), repo -> {
            repo.reset(commit.id(), mode);
            return null;
        }, null);
    }

    /**
     * Squashes consecutive commits, listed newest first as the log shows them, into one, after asking for its message.
     */
    void squash(List<Commit> commits) {
        if (commits.size() < 2) {
            error("Squash", "Select two or more consecutive commits.");
            return;
        }
        var newest = commits.getFirst().id();
        var oldest = commits.getLast().id();
        git.read(repo -> {
            var message = repo.squashMessage(oldest, newest);
            var upstream = repo.status().upstream();
            var pushed = (upstream != null) && (repo.resolve(upstream) != null) && repo.isAncestor(newest, upstream);
            return new String[] {message, pushed ? "pushed" : ""};
        }, found -> {
            var message = new JTextArea(found[0], 12, 60);
            message.setLineWrap(true);
            var form = new JPanel(new BorderLayout(0, 8));
            form.add(new JLabel("Squash " + commits.size() + " commits into one, with this message:"), BorderLayout.NORTH);
            form.add(new JScrollPane(message), BorderLayout.CENTER);
            if (!found[1].isEmpty()) {
                form.add(new JLabel("<html><b>These commits were pushed.</b> Squashing rewrites them, so pushing again needs a "
                    + "force push.</html>"), BorderLayout.SOUTH);
            }
            if (!ask("Squash Commits", form, message) || message.getText().isBlank() || !frame.saveAllFor("squashing")) {
                return;
            }
            git.run("Squash " + commits.size() + " commits", repo -> repo.squash(oldest, newest, message.getText().strip()), null);
        });
    }

    // ---- stashes ------------------------------------------------------------------------------------------------

    void stash() {
        var message = new JTextField(30);
        var untracked = new JCheckBox("Include new (untracked) files", true);
        var form = form(new Row("Message:", message), new Row("", untracked));
        if (!ask("Stash Changes", form, message) || !frame.saveAllFor("stashing")) {
            return;
        }
        git.run("Stash", repo -> repo.stash(message.getText(), untracked.isSelected()), stashed -> {
            if (!stashed) {
                frame.showMessage("No local changes to stash");
            }
        });
    }

    void unstash(Stash stash, boolean pop) {
        if (frame.saveAllFor("applying a stash")) {
            git.run((pop ? "Pop " : "Apply ") + stash.ref(), repo -> repo.unstash(stash, pop), null);
        }
    }

    void dropStash(Stash stash) {
        if (confirm("Drop Stash", "Delete " + stash.ref() + " \"" + stash.message() + "\"? Its changes are lost.")) {
            git.run("Drop " + stash.ref(), repo -> {
                repo.dropStash(stash);
                return null;
            }, null);
        }
    }

    void showStash(Stash stash) {
        var base = stash.commit() + "^1";
        git.read(repo -> repo.changes(base, stash.commit()), files -> new ChangesWindow(
            stash.ref() + " " + stash.message(),
            this,
            files,
            base,
            stash.commit(),
            "Before",
            stash.ref()
        ).setVisible(true));
    }

    // ---- worktrees ----------------------------------------------------------------------------------------------

    /**
     * New Worktree, named after the existing branch {@code existingBranch} or starting from {@code startPoint} when
     * given: asked in the Worktrees tool window.
     */
    void newWorktree(String existingBranch, String startPoint) {
        frame.newWorktree(existingBranch, startPoint);
    }

    // ---- pull requests ------------------------------------------------------------------------------------------

    void loadPullRequests(String state, Consumer<List<PullRequest>> done) {
        var github = git.github();
        git.read(repo -> {
            github.requireAvailable(repo);
            return github.list(repo, state);
        }, done);
    }

    void showPullRequest(PullRequest pullRequest) {
        var github = git.github();
        frame.showMessage("Fetching pull request #" + pullRequest.number() + "…");
        git.read(repo -> github.changes(repo, pullRequest), changes -> {
            frame.showMessage("Pull request #" + pullRequest.number() + ": " + count(changes.files().size(), "changed file"));
            new ChangesWindow(
                "#" + pullRequest.number() + " " + pullRequest.title(),
                this,
                changes.files(),
                changes.base(),
                changes.head(),
                pullRequest.base(),
                pullRequest.head()
            ).setVisible(true);
        });
    }

    void checkoutPullRequest(PullRequest pullRequest) {
        if (frame.saveAllFor("checking out the pull request")) {
            var github = git.github();
            git.run("Checkout pull request #" + pullRequest.number(), repo -> {
                github.checkout(repo, pullRequest);
                return null;
            }, null);
        }
    }

    void mergePullRequest(PullRequest pullRequest, Runnable merged) {
        var methods = new JComboBox<>(GitHub.MergeMethod.values());
        var delete = new JCheckBox("Delete the branch afterwards", true);
        var form = form(new Row("How:", methods), new Row("", delete));
        if (!ask("Merge #" + pullRequest.number() + " into " + pullRequest.base() + " on GitHub", form, methods)) {
            return;
        }
        var method = (GitHub.MergeMethod) methods.getSelectedItem();
        var github = git.github();
        var deleteBranch = delete.isSelected();
        git.run("Merge pull request #" + pullRequest.number(), repo -> github.merge(repo, pullRequest, method, deleteBranch), _ -> {
            frame.showMessage("Merged pull request #" + pullRequest.number());
            merged.run();
        });
    }

    void createPullRequest(Runnable created) {
        if (git.repository() == null) {
            frame.noRepository();
            return;
        }
        var status = git.status();
        if ((status == null) || (status.branch() == null)) {
            error("Create Pull Request", "Check out the branch to open a pull request from.");
            return;
        }
        value record Proposal(String message, List<String> bases) {
        }
        git.read(repo -> {
            var message = repo.message("HEAD");
            var remote = repo.defaultRemote();
            var bases = repo.branches().stream()
                .filter(branch -> branch.isRemote() && branch.remote().equals(remote) && !branch.remoteBranch().equals(status.branch()))
                .map(Branch::remoteBranch)
                .toList();
            return new Proposal(message, bases);
        }, found -> {
            var message = found.message();
            var bases = found.bases();
            var subjectEnd = message.indexOf('\n');
            var title = new JTextField((subjectEnd < 0) ? message : message.substring(0, subjectEnd), 40);
            var body = new JTextArea((subjectEnd < 0) ? "" : message.substring(subjectEnd).strip(), 8, 40);
            body.setLineWrap(true);
            var base = new JComboBox<>(bases.toArray(String[]::new));
            base.setEditable(true);
            for (var preferred : List.of("main", "master", "develop")) {
                if (bases.contains(preferred)) {
                    base.setSelectedItem(preferred);
                    break;
                }
            }
            var draft = new JCheckBox("Draft");
            var form = form(
                new Row("From:", new JLabel(status.branch())),
                new Row("Into:", base),
                new Row("Title:", title),
                new Row("Description:", new JScrollPane(body)),
                new Row("", draft)
            );
            if (!ask("Create Pull Request", form, title) || title.getText().isBlank()) {
                return;
            }
            var github = git.github();
            var into = (String) base.getSelectedItem();
            var heading = title.getText().strip();
            var description = body.getText();
            var isDraft = draft.isSelected();
            git.run("Create pull request", repo -> github.create(repo, heading, description, into, isDraft), url -> {
                created.run();
                if (yes("Pull Request", "Created " + url + "\n\nOpen it in the browser?")) {
                    browse(url);
                }
            });
        });
    }

    void browse(String url) {
        try {
            Desktop.getDesktop().browse(URI.create(url));
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException e) {
            error("Open in Browser", "Cannot open " + url + ": " + e.getMessage());
        }
    }

    // ---- operations in progress and conflicts --------------------------------------------------------------------

    void showConflicts() {
        if (git.repository() == null) {
            frame.noRepository();
            return;
        }
        if ((conflicts == null) || !conflicts.isDisplayable()) {
            conflicts = new ConflictsWindow(this);
        }
        conflicts.update(git.status());
        conflicts.setVisible(true);
        conflicts.toFront();
    }

    /**
     * Opens the merge window on a conflicted file's three versions; saving the result marks the file resolved.
     */
    void mergeConflict(FileStatus file) {
        git.read(repo -> {
            var versions = repo.conflictVersions(file.path());
            var labels = repo.conflictLabels();
            return new Version[] {
                side(repo, versions.base(), file.path(), "Base"),
                side(repo, versions.ours(), file.path(), labels.ours()),
                side(repo, versions.theirs(), file.path(), labels.theirs())
            };
        }, sides -> {
            var output = git.repository().file(file.path());
            var merge = new MergeFrame(sides[0], sides[1], sides[2], output, _ -> {
                git.run("Mark " + file.path() + " resolved", repo -> {
                    repo.markResolved(List.of(file.path()));
                    return null;
                }, null);
            }, () -> { });
            merge.setVisible(true);
        });
    }

    void acceptSide(List<FileStatus> files, boolean ours) {
        git.run("Accept " + (ours ? "left" : "right") + " side", repo -> {
            for (var file : files) {
                repo.acceptSide(file.path(), ours);
            }
            return null;
        }, null);
    }

    void markResolved(List<FileStatus> files) {
        git.run("Mark resolved", repo -> {
            repo.markResolved(paths(files));
            return null;
        }, null);
    }

    void continueOperation() {
        var status = git.status();
        if ((status != null) && !status.conflicts().isEmpty()) {
            error("Continue", "Resolve the remaining " + count(status.conflicts().size(), "conflict") + " first.");
            return;
        }
        if (frame.saveAllFor("continuing")) {
            git.run("Continue " + operationName(), Repository::continueOperation, null);
        }
    }

    void abortOperation() {
        var name = operationName();
        if (confirm("Abort", "Abort the " + name + " and go back to how things were before it?\nResolutions made so far are lost.")) {
            git.run("Abort " + name, repo -> {
                repo.abortOperation();
                return null;
            }, null);
        }
    }

    void skipStep() {
        if (confirm("Skip", "Skip the commit that stopped the " + operationName() + "? Its changes are dropped.")) {
            git.run("Skip commit", Repository::skipStep, null);
        }
    }

    private String operationName() {
        var status = git.status();
        return ((status == null) || (status.operation() == Operation.NONE)) ? "operation" : status.operation().command();
    }

    // ---- files --------------------------------------------------------------------------------------------------

    /**
     * Compares the editor's text with the file in a revision.
     */
    void compareWithRevision(EditorTab tab, String revision, String label) {
        var repo = git.repository();
        if (repo == null) {
            frame.noRepository();
            return;
        }
        var path = repo.relative(tab.path());
        git.read(r -> version(r, revision, path, label), version -> {
            new DiffFrame(new DiffFrame.Fixed(version), frame.diffSide("Editor", tab.path())).setVisible(true);
        });
    }

    void compareWithBranch(EditorTab tab) {
        if (git.repository() == null) {
            frame.noRepository();
            return;
        }
        git.read(Repository::branches, branches -> {
            var names = branches.stream().filter(branch -> !branch.current()).map(Branch::name).toArray(String[]::new);
            if (names.length == 0) {
                error("Compare with Branch", "There is no other branch.");
                return;
            }
            var chosen = (String) JOptionPane.showInputDialog(
                frame,
                "Compare " + tab.path().getFileName() + " with the version on:",
                "Compare with Branch",
                JOptionPane.PLAIN_MESSAGE,
                null,
                names,
                names[0]
            );
            if (chosen != null) {
                compareWithRevision(tab, chosen, chosen);
            }
        });
    }

    void history(EditorTab tab) {
        var repo = git.repository();
        if (repo == null) {
            frame.noRepository();
            return;
        }
        var path = repo.relative(tab.path());
        var window = new HistoryWindow(this, path);
        window.setVisible(true);
    }

    /**
     * Opens the diff of one file between two revisions; {@code to} null means the working tree.
     */
    void showFileDiff(ChangedFile file, String from, String to, String fromLabel, String toLabel) {
        showFileDiff(List.of(file), file, from, to, fromLabel, toLabel);
    }

    /**
     * Opens the diff of {@code file}, one of {@code files} that differ between two revisions, in a window that steps on
     * through the others' diffs; {@code to} null means the working tree.
     */
    void showFileDiff(List<ChangedFile> files, ChangedFile file, String from, String to, String fromLabel, String toLabel) {
        showFileDiff(null, files, file, from, to, fromLabel, toLabel);
    }

    /**
     * Opens a diff as {@link #showFileDiff(List, ChangedFile, String, String, String, String)} does, read from
     * {@code in}, another worktree of the repository (the project's own when null); its working tree side is edited in
     * an editor tab as the project's is.
     */
    void showFileDiff(Repository in,
                      List<ChangedFile> files,
                      ChangedFile file,
                      String from,
                      String to,
                      String fromLabel,
                      String toLabel) {
        var index = Math.max(0, files.indexOf(file));
        var list = files.isEmpty() ? List.of(file) : files;
        showDiffs(in, list, index, each -> fileName(each.path()), (repo, each) -> {
            var before = each.pathBefore();
            var left = (from == null) ? empty(repo, before, fromLabel) : version(repo, from, before, fromLabel);
            if (to == null) {
                return new AgainstWorkingTree(left, repo.file(each.path()));
            }
            return new Revisions(left, version(repo, to, each.path(), toLabel));
        });
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /**
     * Reads from {@code in}, another worktree of the repository, off the event dispatch thread, as the controller reads
     * from the project's own (which a null {@code in} means), and hands the result to {@code done}.
     */
    <T> void readFrom(Repository in, GitController.Task<T> task, Consumer<T> done) {
        if (in == null) {
            git.read(task, done);
            return;
        }
        Thread.ofVirtual().name("git-read").start(() -> {
            try {
                var result = task.run(in);
                SwingUtilities.invokeLater(() -> done.accept(result));
            } catch (GitException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> error("Git", e.getMessage()));
            }
        });
    }

    /**
     * A file's content in a revision ("" for the index) as a diff side; a file missing there is empty.
     */
    static Version version(Repository repo, String revision, String path, String label) throws GitException {
        return side(repo, repo.show(revision, path), path, label);
    }

    private static Version side(Repository repo, byte[] bytes, String path, String label) throws GitException {
        if (bytes == null) {
            return new Version(label + " (no file)", EMPTY, repo.file(path));
        }
        try {
            return new Version(label, Document.decode(bytes), repo.file(path));
        } catch (IOException e) {
            throw new GitException("Cannot show " + path + ": " + e.getMessage(), null);
        }
    }

    private static Version empty(Repository repo, String path, String label) {
        return new Version(label, EMPTY, repo.file(path));
    }

    private static List<String> paths(List<FileStatus> files) {
        return files.stream().map(FileStatus::path).toList();
    }

    static String count(int n, String noun) {
        return n + " " + noun + ((n == 1) ? "" : "s");
    }

    boolean confirm(String title, String message) {
        return JOptionPane.showConfirmDialog(frame, message, title, JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION;
    }

    private boolean yes(String title, String question) {
        return JOptionPane.showConfirmDialog(frame, question, title, JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
    }

    void error(String title, String message) {
        JOptionPane.showMessageDialog(frame, message, title, JOptionPane.WARNING_MESSAGE);
    }

    /**
     * Shows a form in an OK/Cancel dialog with {@code focus} focused (unless it is null); true when OK was pressed.
     */
    boolean ask(String title, JComponent form, JComponent focus) {
        var pane = new JOptionPane(form, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
        var dialog = pane.createDialog(frame, title);
        if (focus != null) {
            dialog.addWindowFocusListener(new WindowAdapter() {
                @Override
                public void windowGainedFocus(WindowEvent event) {
                    focus.requestFocusInWindow();
                }
            });
        }
        dialog.setVisible(true);
        dialog.dispose();
        return Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue());
    }

    /**
     * A line of a form: a label and the field it names.
     */
    value record Row(String label, JComponent field) {
    }

    /**
     * Lays out label and field pairs in two columns.
     */
    static JPanel form(Row... rows) {
        var panel = new JPanel(new GridBagLayout());
        var constraints = new GridBagConstraints();
        constraints.insets = new Insets(3, 3, 3, 3);
        constraints.anchor = GridBagConstraints.WEST;
        for (var i = 0; i < rows.length; i++) {
            constraints.gridy = i;
            constraints.gridx = 0;
            constraints.weightx = 0;
            constraints.fill = GridBagConstraints.NONE;
            constraints.anchor = GridBagConstraints.NORTHWEST;
            panel.add(new JLabel(rows[i].label()), constraints);
            constraints.gridx = 1;
            constraints.weightx = 1;
            constraints.fill = GridBagConstraints.HORIZONTAL;
            panel.add(rows[i].field(), constraints);
        }
        panel.setPreferredSize(new Dimension(Math.max(420, panel.getPreferredSize().width), panel.getPreferredSize().height));
        return panel;
    }
}
