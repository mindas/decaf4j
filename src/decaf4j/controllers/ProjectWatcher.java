package decaf4j.controllers;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;

import decaf4j.models.ProjectFiles;
import decaf4j.models.ProjectFolder;
import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Watches the project folder for files created, changed or deleted by anything: a git command, a build, another editor,
 * or a coding agent working in the background. Every folder the project tree shows is watched; those it leaves out
 * (build output, {@code .git}, tool state) and the {@code .decaf4j} folder are not. Changes come in bursts (a save is
 * a few events, a checkout thousands), so they are gathered until the folder has been quiet for a moment, or for a
 * second at most, and handed over together on the event dispatch thread. When the system drops events because too
 * many came at once, the batch says so, and any file may have changed.
 */
public final class ProjectWatcher {

    /**
     * What a watch tells the window.
     */
    public sealed interface Report permits Changes, Failed {
    }

    /**
     * Files and folders created, changed or deleted, by their paths; {@code listed} when any was created or deleted,
     * so folders list other entries now; {@code lost} when the system dropped events, so any file may have changed.
     */
    public value record Changes(Set<Path> paths, boolean listed, boolean lost) implements Report {
    }

    /**
     * The project cannot be watched (or no longer), for the reason given.
     */
    public value record Failed(String problem) implements Report {
    }

    /**
     * How long the folder must be quiet before the changes gathered are handed over.
     */
    private static final long QUIET_MS = 150;

    /**
     * The longest changes are held back while more keep coming.
     */
    private static final long MAX_WAIT_MS = 1000;

    private final Consumer<Report> listener;

    /**
     * The watch running, or null; touched only on the event dispatch thread.
     */
    private Watch watch;

    /**
     * Creates a watcher that hands its reports to {@code listener}, on the event dispatch thread.
     */
    public ProjectWatcher(Consumer<Report> listener) {
        this.listener = listener;
    }

    /**
     * Watches a project folder from now on, in place of the one watched before, if any.
     */
    public void watch(Path root) {
        close();
        var started = new Watch(root);
        watch = started;
        Thread.ofVirtual().name("project-watcher").start(started::run);
    }

    /**
     * Stops watching.
     */
    public void close() {
        if (watch != null) {
            watch.stop();
            watch = null;
        }
    }

    /**
     * Hands a report over on the event dispatch thread, unless the watch it comes from was stopped meanwhile.
     */
    private void report(Watch from, Report report) {
        SwingUtilities.invokeLater(() -> {
            if (watch == from) {
                listener.accept(report);
            }
        });
    }

    /**
     * One folder watched, on a thread of its own; identity class, as the watcher tells its own watch from one stopped.
     */
    private final class Watch {

        private final Path root;
        private volatile WatchService service;
        private volatile boolean stopped;

        Watch(Path root) {
            this.root = root;
        }

        void run() {
            try {
                service = FileSystems.getDefault().newWatchService();
                if (stopped) {
                    service.close();
                    return;
                }
                register(root, null);
                while (true) {
                    var batch = new Batch();
                    take(service.take(), batch);
                    var deadline = System.currentTimeMillis() + MAX_WAIT_MS;
                    while (System.currentTimeMillis() < deadline) {
                        var next = service.poll(QUIET_MS, TimeUnit.MILLISECONDS);
                        if (next == null) {
                            break;
                        }
                        take(next, batch);
                    }
                    if (!batch.paths.isEmpty() || batch.lost) {
                        report(this, new Changes(Set.copyOf(batch.paths), batch.listed, batch.lost));
                    }
                }
            } catch (ClosedWatchServiceException | InterruptedException _) {
                // Stopped.
            } catch (IOException e) {
                if (!stopped) {
                    report(this, new Failed(e.getMessage()));
                }
                stop();
            }
        }

        void stop() {
            stopped = true;
            var current = service;
            if (current != null) {
                try {
                    current.close();
                } catch (IOException _) {
                    // Closing is all that is left to do.
                }
            }
        }

        /**
         * Takes the events of one folder into the batch: a folder created is watched too, and the files already in it
         * count as created, since they may have been written before it was watched.
         */
        private void take(WatchKey key, Batch batch) throws IOException {
            var folder = (Path) key.watchable();
            for (var event : key.pollEvents()) {
                if (event.kind() == OVERFLOW) {
                    batch.lost = true;
                    continue;
                }
                var path = folder.resolve((Path) event.context());
                if (leftOut(path)) {
                    continue;
                }
                var directory = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
                if (event.kind() == ENTRY_CREATE) {
                    batch.listed = true;
                    batch.paths.add(path);
                    if (directory) {
                        register(path, batch.paths);
                    }
                } else if (event.kind() == ENTRY_DELETE) {
                    batch.listed = true;
                    batch.paths.add(path);
                } else if (!directory) {
                    batch.paths.add(path);
                }
            }
            key.reset();
        }

        /**
         * Watches a folder and the folders under it that the project shows; {@code found}, unless null, gets the files
         * in them.
         */
        private void register(Path folder, Set<Path> found) throws IOException {
            Files.walkFileTree(folder, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                    if (!dir.equals(root) && leftOut(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    try {
                        dir.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY);
                    } catch (IOException e) {
                        if (Files.isDirectory(dir)) {
                            // Out of watches, most likely (Linux allows fs.inotify.max_user_watches of them).
                            throw new IOException("cannot watch " + root.relativize(dir) + ": " + e.getMessage(), e);
                        }
                        // Deleted before it could be watched.
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if ((found != null) && !leftOut(file)) {
                        found.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    /**
     * The changes gathered for one report; identity class, as it is filled in place while events come.
     */
    private static final class Batch {

        private final Set<Path> paths = new LinkedHashSet<>();
        private boolean listed;
        private boolean lost;
    }

    private static boolean leftOut(Path path) {
        return ProjectFiles.isIgnored(path) || path.getFileName().toString().equals(ProjectFolder.NAME);
    }
}
