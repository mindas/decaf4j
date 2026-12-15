package decaf4j.controllers;

import decaf4j.models.DiskState;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Notices files open in the editor changing on disk, by a git command, another program or another window: checks them
 * against the state each editor knows, on a virtual thread, and hands back those that are no longer as known. A check
 * reads a file only when its time or size has changed, so checking often costs little. Checks asked for while one is
 * waiting to run are dropped: the waiting one sees the same files.
 */
public final class DiskController {

    /**
     * A file open in the editor, and the state its editor knows it in.
     */
    public value record Opened(Path file, DiskState known) {
    }

    /**
     * What became of a file since the state the check started from.
     */
    public value record Result(Path file, DiskState known, DiskState.Change change) {
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("disk-check").factory());
    private final AtomicBoolean waiting = new AtomicBoolean();

    /**
     * Checks files in the background; {@code done} gets, on the event dispatch thread, those that changed, were deleted,
     * or were written again without a change (so their editors can take the newer time), unless there are none.
     */
    public void check(List<Opened> files, Consumer<List<Result>> done) {
        if (files.isEmpty() || !waiting.compareAndSet(false, true)) {
            return;
        }
        var checked = List.copyOf(files);
        worker.execute(() -> {
            waiting.set(false);
            var results = check(checked);
            if (!results.isEmpty()) {
                SwingUtilities.invokeLater(() -> done.accept(results));
            }
        });
    }

    /**
     * Checks files now, on the calling thread.
     */
    public static List<Result> check(List<Opened> files) {
        var results = new ArrayList<Result>();
        for (var file : files) {
            var change = DiskState.check(file.file(), file.known());
            if (!((change instanceof DiskState.Unchanged(var now)) && now.equals(file.known()))) {
                results.add(new Result(file.file(), file.known(), change));
            }
        }
        return results;
    }

    /**
     * Stops checking; a check running finishes on its own.
     */
    public void close() {
        worker.shutdown();
    }
}
