package decaf4j.controllers;

import decaf4j.git.Git;
import decaf4j.git.GitException;
import decaf4j.git.GitHub;
import decaf4j.git.Outcome;
import decaf4j.git.Repository;
import decaf4j.git.Status;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * The project's git repository, kept up to date for the window. Git commands run one at a time on a background thread,
 * in the order asked, and their results come back on the event dispatch thread. Every couple of seconds the controller
 * also looks at the repository's marker files, so a checkout or commit made in a terminal shows up without the window
 * having to ask.
 */
public final class GitController {

    private static final long POLL_MILLIS = 2000;

    /**
     * What the controller tells the window. All calls arrive on the event dispatch thread.
     */
    public interface View {

        /**
         * The repository's state changed; {@code status} is null when the project is not in a repository.
         */
        void gitChanged(Status status);

        /**
         * Files in the working tree may have changed, by a git command or outside decaf4j.
         */
        void filesChanged();

        /**
         * A command stopped with conflicts to resolve.
         */
        void conflictsAppeared(Status status);

        void showMessage(String text);

        void showError(String title, String message);

        /**
         * A git command was asked for, but the project is not in a repository (or git could not run): explain why.
         */
        void noRepository();
    }

    /**
     * Work to do with the repository on the background thread.
     */
    public interface Task<T> {
        T run(Repository repository) throws GitException;
    }

    private final Git git;
    private final GitHub github;
    private final View view;

    /**
     * Whom git's work is done for, in the Activity Monitor: the project opened.
     */
    private final CpuUse.Owner cpu = new CpuUse.Owner("");
    private final CpuUse.Use commands = new CpuUse.Use(Work.GIT.key(), cpu);
    private final CpuUse.Use statusReads = new CpuUse.Use(Work.GIT_STATUS.key(), cpu);

    /**
     * Runs the commands that change the repository, and reads its status, one at a time, in order, on a virtual thread:
     * a command spends nearly all its time waiting for git, which a virtual thread does without holding a platform
     * thread. What only reads it (a log, a blame, a diff) runs on a virtual thread of its own instead (see
     * {@link #read}).
     */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(CpuUse.virtualThreads("git", commands));
    private final Activities activities = new Activities();

    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor(
        CpuUse.virtualThreads("git-poll", statusReads)
    );

    /**
     * Whether the status is read again whenever the repository changes (Git status, a kind of background work).
     */
    private volatile boolean watching = true;

    private final AtomicBoolean refreshWaiting = new AtomicBoolean();

    /**
     * For each reader that reads again and again (a view that refreshes), the number of its latest read: as reads do
     * not wait for each other, an older one can end last, and its result is dropped. Weak, so a closed view goes.
     */
    private final Map<Object, Long> latestReads = Collections.synchronizedMap(new WeakHashMap<>());

    private final AtomicLong reads = new AtomicLong();
    private volatile Repository repository;
    private volatile String fingerprint = "";
    private volatile Status status;
    private volatile String problem;
    private boolean versionChecked;

    public GitController(Git git, GitHub github, View view) {
        this.git = git;
        this.github = github;
        this.view = view;
        poller.scheduleWithFixedDelay(this::poll, POLL_MILLIS, POLL_MILLIS, TimeUnit.MILLISECONDS);
    }

    public Repository repository() {
        return repository;
    }

    public GitHub github() {
        return github;
    }

    /**
     * Why there is no repository although the project is in one: git is missing, too old, or refused it; null
     * otherwise.
     */
    public String problem() {
        return problem;
    }

    /**
     * The last status read, or null when the project is not in a repository.
     */
    public Status status() {
        return status;
    }

    /**
     * Looks for the repository that contains the project folder.
     */
    public void open(Path folder) {
        cpu.rename(String.valueOf(folder.getFileName()));
        worker.execute(() -> {
            try {
                if (!versionChecked) {
                    git.requireSupportedVersion();
                    versionChecked = true;
                }
                repository = Repository.find(git, folder);
                problem = null;
            } catch (GitException e) {
                repository = null;
                problem = e.getMessage();
                SwingUtilities.invokeLater(() -> view.showMessage("Git: " + e.getMessage()));
            }
            readStatus(false);
        });
    }

    /**
     * Reads the status again, for example after a file was saved or the window got the focus back.
     */
    public void refresh() {
        // Asked for again while one waits to run, it is not queued twice: the waiting one reads the newer status.
        if (refreshWaiting.compareAndSet(false, true)) {
            worker.execute(() -> {
                refreshWaiting.set(false);
                readStatus(false);
            });
        }
    }

    /**
     * Runs a command that changes the repository. While it runs the status bar says {@code description}; afterwards
     * the status is read again, the window is told that files may have changed, and {@code done} gets the result. A
     * result that is an {@link Outcome} with conflicts also opens the conflicts. A failure is shown as an error.
     */
    public <T> void run(String description, Task<T> task, Consumer<T> done) {
        var current = repository;
        if (current == null) {
            view.noRepository();
            return;
        }
        view.showMessage(description + "…");
        worker.execute(() -> {
            try (var _ = activities.start(description)) {
                var result = task.run(current);
                var conflicted = (result instanceof Outcome outcome) && outcome.conflicted();
                var fresh = readStatusNow(current);
                SwingUtilities.invokeLater(() -> {
                    publish(fresh);
                    view.filesChanged();
                    view.showMessage(description + (conflicted ? ": stopped on conflicts" : ": done"));
                    if (done != null) {
                        done.accept(result);
                    }
                    if (conflicted) {
                        view.conflictsAppeared(fresh);
                    }
                });
            } catch (GitException | RuntimeException e) {
                var fresh = readStatusNow(current);
                SwingUtilities.invokeLater(() -> {
                    publish(fresh);
                    view.filesChanged();
                    view.showMessage(description + ": failed");
                    view.showError(description, e.getMessage());
                });
            }
        });
    }

    /**
     * Reads something from the repository without changing it, and hands it to {@code done}. It runs on a virtual thread
     * of its own, at once, rather than after the commands waiting: a log or a blame opened while a push or a fetch takes
     * its time comes straight away, showing the repository as it is while the command runs.
     */
    public <T> void read(Task<T> task, Consumer<T> done) {
        read(null, task, done);
    }

    /**
     * Reads something from the repository for {@code reader}, which reads again and again (a view that refreshes), as
     * {@link #read(Task, Consumer)} does; {@code done} gets the result only if {@code reader} has not started a newer
     * read meanwhile. A null {@code reader} gets every result.
     */
    public <T> void read(Object reader, Task<T> task, Consumer<T> done) {
        read(reader, Work.GIT, task, done);
    }

    /**
     * Reads as {@link #read(Object, Task, Consumer)} does, with the CPU git uses counted for {@code work} in the Activity
     * Monitor rather than for git commands.
     */
    public <T> void read(Object reader, Work work, Task<T> task, Consumer<T> done) {
        var current = repository;
        if (current == null) {
            return;
        }
        var number = reads.incrementAndGet();
        if (reader != null) {
            latestReads.put(reader, number);
        }
        var use = (work == Work.GIT) ? commands : new CpuUse.Use(work.key(), cpu);
        CpuUse.virtualThreads("git-read", use).newThread(() -> {
            try (var _ = activities.start("Reading from git")) {
                var result = task.run(current);
                SwingUtilities.invokeLater(() -> {
                    if ((reader == null) || Long.valueOf(number).equals(latestReads.get(reader))) {
                        done.accept(result);
                    }
                });
            } catch (GitException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> view.showError("Git", e.getMessage()));
            }
        }).start();
    }

    /**
     * Reads the status again whenever the repository changes, or stops doing so; off, it is read only when asked
     * ({@link #refresh}) and after commands.
     */
    public void watchRepository(boolean on) {
        watching = on;
    }

    /**
     * The work running in the background that the user may be waiting on.
     */
    public Activities activities() {
        return activities;
    }

    /**
     * Stops the background threads; a command already running finishes on its own.
     */
    public void close() {
        poller.shutdownNow();
        worker.shutdown();
    }

    private void poll() {
        var current = repository;
        if ((current == null) || !watching) {
            return;
        }
        var now = current.dir().fingerprint();
        if (!now.equals(fingerprint)) {
            worker.execute(() -> readStatus(true));
        }
    }

    /**
     * Reads the status on the worker thread and publishes it; {@code external} says the change came from outside, so
     * the window should look at its files too.
     */
    private void readStatus(boolean external) {
        CpuUse.as(statusReads, () -> readStatusAndPublish(external));
    }

    private void readStatusAndPublish(boolean external) {
        var current = repository;
        var fresh = (current == null) ? null : readStatusNow(current);
        SwingUtilities.invokeLater(() -> {
            publish(fresh);
            if (external) {
                view.filesChanged();
            }
        });
    }

    private Status readStatusNow(Repository current) {
        try {
            // Taken before the status, so a change made while it is read is seen at the next poll.
            fingerprint = current.dir().fingerprint();
            return current.status();
        } catch (GitException e) {
            SwingUtilities.invokeLater(() -> view.showMessage("Git: " + e.getMessage()));
            return status;
        }
    }

    private void publish(Status fresh) {
        status = fresh;
        view.gitChanged(fresh);
    }
}
