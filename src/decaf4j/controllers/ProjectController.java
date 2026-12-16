package decaf4j.controllers;

import decaf4j.models.ProjectFolder;
import decaf4j.models.ProjectSettings;
import decaf4j.models.Work;
import decaf4j.navigation.SourceFile;
import decaf4j.navigation.SymbolIndex;
import decaf4j.process.CpuUse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * The open project: its root folder, its settings, and the index of the declarations in it. Opening a project creates
 * its {@code .decaf4j} folder, reads its settings, and indexes it on a background thread; saving a file, or a change
 * to it on disk, re-indexes just that file.
 */
public final class ProjectController {

    private final SymbolIndex index = new SymbolIndex();
    private final AtomicInteger generation = new AtomicInteger();

    /**
     * Indexes files changed on disk one batch after another, so an older read never lands after a newer one.
     */
    private final Activities activities = new Activities();
    private final CpuUse.Owner cpu = new CpuUse.Owner("");
    private final CpuUse.Use indexing = new CpuUse.Use(Work.INDEXING.key(), cpu);
    private final ExecutorService fileIndexer = Executors.newSingleThreadExecutor(CpuUse.threads("file-indexer", indexing));

    private final Consumer<String> status;
    private Path root;
    private ProjectSettings settings = ProjectSettings.DEFAULT;
    private String settingsProblem;

    /**
     * Creates a controller that reports indexing progress to {@code status}, on the event dispatch thread.
     */
    public ProjectController(Consumer<String> status) {
        this.status = status;
    }

    public SymbolIndex index() {
        return index;
    }

    /**
     * The project's folder, or null before one is opened.
     */
    public Path root() {
        return root;
    }

    /**
     * Makes a folder the project and indexes it in the background, abandoning any indexing still running for the
     * previous one. Returns the folder as an absolute, normalized path.
     */
    public Path open(Path folder) {
        var newRoot = folder.toAbsolutePath().normalize();
        root = newRoot;
        cpu.rename(String.valueOf(newRoot.getFileName()));
        openSettings(newRoot);
        index.clear();
        var current = generation.incrementAndGet();
        status.accept("Indexing " + newRoot + "…");
        CpuUse.start("project-indexer", indexing, () -> {
            try (var _ = activities.start("Indexing " + newRoot.getFileName())) {
                var started = System.nanoTime();
                var stats = index.indexProject(
                    newRoot,
                    () -> generation.get() != current,
                    text -> report(current, text),
                    CpuUse.threads("indexer", indexing)
                );
                var millis = (System.nanoTime() - started) / 1_000_000;
                report(current, "Indexed %,d files, %,d declarations in %,d ms".formatted(stats.files(), stats.symbols(), millis));
            }
        });
        return newRoot;
    }

    /**
     * The work running in the background that the user may be waiting on.
     */
    public Activities activities() {
        return activities;
    }

    /**
     * The open project's settings; the defaults before a project is opened, or when its settings cannot be read.
     */
    public ProjectSettings settings() {
        return settings;
    }

    /**
     * Why the open project's {@code .decaf4j} folder or settings could not be written or read, or null when they could.
     */
    public String settingsProblem() {
        return settingsProblem;
    }

    /**
     * Keeps new settings for the open project. Throws when they cannot be written; the settings in use change anyway,
     * until the project is opened again.
     */
    public void saveSettings(ProjectSettings changed) throws IOException {
        settings = changed;
        if (root != null) {
            changed.save(root);
        }
    }

    /**
     * Creates the project's {@code .decaf4j} folder, with its settings file, unless they are there, and reads the
     * settings. A project that cannot be written, or settings that cannot be read, leave the defaults in use, and the
     * reason in {@link #settingsProblem()}.
     */
    private void openSettings(Path project) {
        settings = ProjectSettings.DEFAULT;
        settingsProblem = null;
        try {
            settings = ProjectSettings.load(project);
        } catch (IOException | RuntimeException e) {
            settingsProblem = "Cannot read " + ProjectFolder.NAME + "/" + ProjectSettings.FILE + ": " + e.getMessage();
            return;
        }
        try {
            ProjectFolder.create(project);
            if (!Files.isRegularFile(ProjectSettings.location(project))) {
                settings.save(project);
            }
        } catch (IOException | RuntimeException e) {
            settingsProblem = "Cannot write " + ProjectFolder.NAME + " in the project, so its settings are not kept: " + e.getMessage();
        }
    }

    /**
     * Indexes the whole project again in the background, after something such as a checkout changed many files.
     */
    public void reindexAll() {
        if (root != null) {
            open(root);
        }
    }

    /**
     * Replaces a file's entries in the index with its current declarations.
     */
    public void reindex(SourceFile file) {
        var language = file.highlighter().language();
        index.put(file.path(), SymbolIndex.extract(file.path(), file.document().lines(), language));
    }

    /**
     * Indexes files again as they are on disk now, in the background, after something other than the editor changed,
     * created or deleted them; a folder deleted takes the files indexed under it along.
     */
    public void reindexFiles(List<Path> files) {
        if (files.isEmpty()) {
            return;
        }
        var changed = List.copyOf(files);
        fileIndexer.execute(() -> {
            for (var file : changed) {
                index.update(file);
                if (!Files.exists(file)) {
                    index.removeUnder(file);
                }
            }
        });
    }

    /**
     * Stops indexing: indexing the whole project stops at its next file, and files changed on disk are indexed no more.
     */
    public void close() {
        generation.incrementAndGet();
        fileIndexer.shutdown();
    }

    /**
     * Shows a path relative to the project folder when it is inside it.
     */
    public Path shorten(Path file) {
        return ((root != null) && file.startsWith(root)) ? root.relativize(file) : file;
    }

    private void report(int forGeneration, String text) {
        SwingUtilities.invokeLater(() -> {
            if (generation.get() == forGeneration) {
                status.accept(text);
            }
        });
    }
}
