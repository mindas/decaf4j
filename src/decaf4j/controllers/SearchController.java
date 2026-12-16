package decaf4j.controllers;

import decaf4j.models.FileSearch;
import decaf4j.models.TextSearch;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Find in Files and Replace in Files: searches the files of a folder in the background and reports what it finds as it
 * goes, in the order of the files' paths. Files are searched a chunk at a time, each file in a subtask on a virtual
 * thread of its own, so a large project is searched on every core while the matches still arrive in order. Files open
 * in the editor are searched as they are there, edits not yet saved included. One search runs at a time: starting one
 * stops the last. Replacing writes the files that are not open, in the background too.
 */
public final class SearchController {

    /**
     * The most matches one search finds.
     */
    public static final int LIMIT = 20_000;

    /**
     * How many files are searched at the same time, and reported together.
     */
    private static final int CHUNK = 64;

    /**
     * What to search: the files of {@code folder} that {@code mask} lets in, for what {@code search} looks for; when
     * {@code replace} is not null, what its matches are to be replaced with, which each match found comes with.
     */
    public value record Request(Path folder, FileSearch.FileMask mask, TextSearch search, String replace) {

        public Request(Path folder, FileSearch.FileMask mask, TextSearch search) {
            this(folder, mask, search, null);
        }
    }

    /**
     * Matches to replace in one file, as a search found them.
     */
    public value record FileReplace(Path file, List<FileSearch.Hit> hits) {

        public FileReplace {
            hits = List.copyOf(hits);
        }
    }

    /**
     * What replacing did in one file.
     */
    public sealed interface Replaced permits Done, Failed {

        Path file();
    }

    /**
     * The file was written with {@code count} matches replaced.
     */
    public value record Done(Path file, int count) implements Replaced {
    }

    /**
     * The file was left as it was, for the reason given.
     */
    public value record Failed(Path file, String problem) implements Replaced {
    }

    /**
     * How a search ended: how many matches it found, in how many files, of how many it searched out of how many there
     * were; whether it was stopped, or stopped itself at {@link #LIMIT}; and how long it took.
     */
    public value record Summary(int matches, int files, int searched, int total, boolean stopped, boolean limited, long millis) {
    }

    /**
     * Where a search reports to. It is called on the search's own thread.
     */
    public interface Results {

        /**
         * Files with matches, in order, found among the first {@code searched} of {@code total} files.
         */
        void found(List<FileSearch.FileHits> files, int searched, int total);

        void finished(Summary summary);

        /**
         * The search could not start, as when its folder cannot be read.
         */
        void failed(String problem);
    }

    /**
     * A running search. It is an identity class: it stands for one search, whose state changes as it runs and stops.
     */
    public static final class Search {

        private final AtomicBoolean stopped = new AtomicBoolean();
        private volatile boolean running = true;

        private Search() {
        }

        /**
         * Stops the search; it reports how far it got.
         */
        public void stop() {
            stopped.set(true);
        }

        public boolean isRunning() {
            return running;
        }
    }

    /**
     * The search running, or the last one; read on any thread, as a search's results may stop it.
     */
    private volatile Search current;
    private final Activities activities = new Activities();

    /**
     * Whom searches are done for, in the Activity Monitor: the project opened. They read and match files themselves, so
     * they run on platform threads, whose CPU the monitor counts.
     */
    private final CpuUse.Owner cpu = new CpuUse.Owner("");
    private final CpuUse.Use searching = new CpuUse.Use(Work.SEARCH.key(), cpu);

    /**
     * Takes a project as the one searches are done for.
     */
    public void open(Path folder) {
        cpu.rename(String.valueOf(folder.getFileName()));
    }

    /**
     * Starts a search, stopping the one running, if any. {@code open} holds the lines of the files open in the editor.
     */
    public Search start(Request request, Map<Path, List<String>> open, Results results) {
        stop();
        var search = new Search();
        current = search;
        var openLines = Map.copyOf(open);
        CpuUse.start("find-in-files", searching, () -> {
            try (var _ = activities.start("Searching in files")) {
                run(request, openLines, results, search.stopped);
            } catch (RuntimeException e) {
                results.failed("Find in Files failed: " + e);
            } finally {
                search.running = false;
            }
        });
        return search;
    }

    /**
     * Replaces matches in files that are not open, in the background, and reports what it did in each file, in the order
     * given, on the thread that replaced them. A file that changed since the search, so that a match is no longer where it
     * was, is left as it was.
     */
    public void replace(List<FileReplace> files, TextSearch search, String replace, Consumer<List<Replaced>> done) {
        var replacing = List.copyOf(files);
        CpuUse.start("replace-in-files", searching, () -> {
            var outcomes = new ArrayList<Replaced>();
            try (var _ = activities.start("Replacing in files")) {
                for (var file : replacing) {
                    outcomes.add(replaceIn(file, search, replace));
                }
            } finally {
                done.accept(outcomes);
            }
        });
    }

    private static Replaced replaceIn(FileReplace file, TextSearch search, String replace) {
        try {
            return new Done(file.file(), FileSearch.replaceInFile(file.file(), file.hits(), search, replace));
        } catch (IOException e) {
            return new Failed(file.file(), "cannot write it: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return new Failed(file.file(), e.getMessage());
        } catch (RuntimeException | StackOverflowError e) {
            return new Failed(file.file(), "replacing failed: " + e);
        }
    }

    /**
     * The work running in the background that the user may be waiting on.
     */
    public Activities activities() {
        return activities;
    }

    /**
     * Stops the running search, if any.
     */
    public void stop() {
        var running = current;
        if (running != null) {
            running.stop();
        }
    }

    private static void run(Request request, Map<Path, List<String>> open, Results results, AtomicBoolean stopped) {
        var started = System.nanoTime();
        List<Path> files;
        try {
            files = FileSearch.files(request.folder(), request.mask(), stopped::get);
        } catch (IOException | IllegalArgumentException e) {
            results.failed("Cannot search " + request.folder() + ": " + e.getMessage());
            return;
        }
        var matches = 0;
        var withMatches = 0;
        var searched = 0;
        var limited = false;
        for (var from = 0; (from < files.size()) && !limited && !stopped.get(); from += CHUNK) {
            var chunk = files.subList(from, Math.min(files.size(), from + CHUNK));
            List<FileSearch.FileHits> found;
            try {
                found = searchChunk(chunk, open, request, LIMIT - matches);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                stopped.set(true);
                break;
            }
            var batch = new ArrayList<FileSearch.FileHits>();
            for (var hits : found) {
                var room = LIMIT - matches;
                if (hits.count() >= room) {
                    hits = hits.first(room);
                    limited = true;
                }
                batch.add(hits);
                matches += hits.count();
                withMatches++;
                if (limited) {
                    break;
                }
            }
            searched += chunk.size();
            results.found(batch, searched, files.size());
        }
        var millis = (System.nanoTime() - started) / 1_000_000;
        results.finished(new Summary(matches, withMatches, searched, files.size(), stopped.get() && !limited, limited, millis));
    }

    /**
     * Searches files at the same time, each in a subtask, and returns those with matches in the files' order.
     */
    private static List<FileSearch.FileHits> searchChunk(List<Path> files,
                                                         Map<Path, List<String>> open,
                                                         Request request,
                                                         int limit) throws InterruptedException {
        try (var scope = StructuredTaskScope.<FileSearch.FileHits>open()) {
            var subtasks = new ArrayList<StructuredTaskScope.Subtask<FileSearch.FileHits>>();
            for (var file : files) {
                subtasks.add(scope.fork(() -> searchFile(file, open, request, limit)));
            }
            scope.join();
            var found = new ArrayList<FileSearch.FileHits>();
            for (var subtask : subtasks) {
                if (subtask.get() != null) {
                    found.add(subtask.get());
                }
            }
            return found;
        } catch (ExecutionException e) {
            // Subtasks catch what a file can throw, so this is a bug; it should not end the search unseen.
            throw new IllegalStateException(e.getCause());
        }
    }

    private static FileSearch.FileHits searchFile(Path file, Map<Path, List<String>> open, Request request, int limit) {
        var lines = open.containsKey(file) ? open.get(file) : FileSearch.read(file);
        if (lines == null) {
            return null;
        }
        try {
            return FileSearch.search(file, lines, request.search(), limit, request.replace());
        } catch (RuntimeException | StackOverflowError _) {
            // A regular expression can overflow the stack on a long line: such a file is left out.
            return null;
        }
    }
}
