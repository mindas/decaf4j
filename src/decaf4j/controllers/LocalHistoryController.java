package decaf4j.controllers;

import com.google.common.hash.Hashing;
import decaf4j.history.HistoryStore;
import decaf4j.history.ProjectHistory;
import decaf4j.models.CacheFolder;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * The local history of the project a window has open: kept on a thread of its own, from what the window tells it was
 * saved and changed on disk, in decaf4j's cache folder. When a project opens, its files are compared with what they last
 * held, so what changed while decaf4j was not there is noticed too. While it is off (Local history, a kind of background
 * work), nothing is kept and nothing can be asked.
 */
public final class LocalHistoryController {

    /**
     * The most the contents of a project's history take on disk.
     */
    private static final long MAX_BYTES = 500_000_000L;

    private static final int LAST_WRITES_MILLIS = 2000;

    private static final String SAVED = "Saved";
    private static final String OUTSIDE = "Changed outside the editor";
    private static final String AWAY = "Changed while the project was not open";

    /**
     * Something asked of a project's history.
     */
    public interface Question<T> {
        T ask(ProjectHistory history) throws IOException;
    }

    private final Consumer<String> messages;
    private final CpuUse.Owner cpu = new CpuUse.Owner("");
    private final ExecutorService thread = Executors.newSingleThreadExecutor(
        CpuUse.threads("local-history", new CpuUse.Use(Work.LOCAL_HISTORY.key(), cpu))
    );
    private final Activities activities = new Activities();

    /**
     * Counts the projects opened and closed, so that going through the files of one no longer open stops.
     */
    private final AtomicInteger generation = new AtomicInteger();

    /**
     * What is kept, or null while nothing is; touched only on the thread.
     */
    private ProjectHistory history;

    /**
     * The project whose history is kept or, while it is off, would be, and for how long; on the event dispatch thread.
     */
    private Path root;
    private int days;
    private boolean on;

    /**
     * A controller that says what goes wrong to {@code messages}, on the event dispatch thread.
     */
    public LocalHistoryController(Consumer<String> messages) {
        this.messages = messages;
    }

    /**
     * Keeps the history of a project from now on, in place of the one before; {@code keptDays} is how far back it goes.
     */
    public void open(Path folder, int keptDays, boolean keep) {
        root = folder.toAbsolutePath().normalize();
        days = keptDays;
        on = keep;
        cpu.rename(String.valueOf(root.getFileName()));
        start();
    }

    /**
     * Starts or stops keeping history, or changes how far back it goes from the next time the project opens.
     */
    public void configure(int keptDays, boolean keep) {
        days = keptDays;
        if ((root != null) && (keep != on)) {
            on = keep;
            start();
        }
    }

    public boolean isOn() {
        return on && (root != null);
    }

    private void start() {
        var mine = generation.incrementAndGet();
        var folder = root;
        var keep = on;
        var cutoff = System.currentTimeMillis() - Duration.ofDays(Math.max(1, days)).toMillis();
        submit(() -> {
            closeHistory();
            if (!keep || (mine != generation.get())) {
                return;
            }
            try (var _ = activities.start("Bringing local history up to date")) {
                history = new ProjectHistory(folder, new HistoryStore(location(folder), cutoff, MAX_BYTES));
                history.scan(AWAY, () -> mine != generation.get());
            } catch (IOException e) {
                say("There is no local history for this project: " + e.getMessage());
            }
        });
    }

    /**
     * Where a project's history is kept: in a folder named by its own and a digest of its path.
     */
    static Path location(Path project) {
        var digest = Hashing.sha256().hashString(project.toString(), StandardCharsets.UTF_8).toString().substring(0, 12);
        return CacheFolder.of("local-history").resolve(project.getFileName() + "-" + digest);
    }

    /**
     * A file was saved from the editor.
     */
    public void saved(Path file) {
        write(history -> history.changed(List.of(file), SAVED));
    }

    /**
     * Files were created, changed or deleted on disk, by the editor or by anything else; {@code lost} when others may have
     * been, so that all are looked at.
     */
    public void changedOnDisk(Collection<Path> paths, boolean lost) {
        if (lost) {
            var mine = generation.get();
            write(history -> history.scan(OUTSIDE, () -> mine != generation.get()));
        } else {
            write(history -> history.changed(paths, OUTSIDE));
        }
    }

    /**
     * Files were written, or deleted, by decaf4j for {@code cause}.
     */
    public void changedBy(Collection<Path> files, String cause) {
        var written = List.copyOf(files);
        write(history -> history.changed(written, cause));
    }

    /**
     * Keeps edits of a file that are given up without having been saved.
     */
    public void discarded(Path file, String text) {
        write(history -> history.keep(file, text.getBytes(StandardCharsets.UTF_8), "Edits not saved, given up"));
    }

    /**
     * Names how the project is now.
     */
    public void label(String text) {
        write(history -> history.label(text));
    }

    /**
     * Asks something of the history, once what it was told before has been taken in; {@code answer} gets it on the event
     * dispatch thread. Says so instead when there is no history.
     */
    public <T> void ask(Question<T> question, Consumer<T> answer) {
        submit(() -> {
            if (history == null) {
                say("There is no local history: Settings › Background Work turns it on");
                return;
            }
            try {
                var found = question.ask(history);
                SwingUtilities.invokeLater(() -> answer.accept(found));
            } catch (IOException | RuntimeException e) {
                say("Cannot read the local history: " + e.getMessage());
            }
        });
    }

    private interface Change {
        void make(ProjectHistory history) throws IOException;
    }

    private void write(Change change) {
        submit(() -> {
            if (history != null) {
                try {
                    change.make(history);
                } catch (IOException e) {
                    say("Cannot keep local history: " + e.getMessage());
                }
            }
        });
    }

    private void submit(Runnable task) {
        try {
            thread.execute(task);
        } catch (RejectedExecutionException _) {
            // Closed: the window is going away.
        }
    }

    private void say(String text) {
        SwingUtilities.invokeLater(() -> messages.accept(text));
    }

    /**
     * The work running in the background that the user may be waiting on.
     */
    public Activities activities() {
        return activities;
    }

    /**
     * Stops keeping history, once what was told before has been.
     */
    public void close() {
        generation.incrementAndGet();
        submit(this::closeHistory);
        thread.shutdown();
        try {
            // decaf4j may end next: what was just saved is to be in the history.
            thread.awaitTermination(LAST_WRITES_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    private void closeHistory() {
        if (history == null) {
            return;
        }
        try {
            history.close();
        } catch (IOException _) {
            // All it was told is written already.
        }
        history = null;
    }
}
