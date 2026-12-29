package decaf4j.views;

import decaf4j.controllers.LocalHistoryController;
import decaf4j.diff.MergeChunk;
import decaf4j.diff.Side;
import decaf4j.diff.ThreeWayMerge;
import decaf4j.diff.TwoWayDiff;
import decaf4j.diff.WhitespaceMode;
import decaf4j.history.ProjectHistory.Difference;
import decaf4j.history.ProjectHistory.Moment;
import decaf4j.history.ProjectHistory;
import decaf4j.models.Document;
import decaf4j.views.DiffFrame.Fixed;
import decaf4j.views.DiffFrame.Sides;
import decaf4j.views.LocalHistoryWindow.Comparison;
import decaf4j.views.LocalHistoryWindow.FileRow;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JOptionPane;

/**
 * Local history in a window of decaf4j: shows that of a file, of the lines selected in it, of a folder or of the project;
 * puts files back as they were; undoes a change made since, merging with what came after it; and puts labels.
 */
final class LocalHistoryTool {

    private final IdeFrame frame;
    private final LocalHistoryController history;

    LocalHistoryTool(IdeFrame frame, LocalHistoryController history) {
        this.frame = frame;
        this.history = history;
    }

    /**
     * Shows the history of a file or folder of the project.
     */
    LocalHistoryWindow show(Path at) {
        return open(at, null);
    }

    /**
     * Shows the versions of the file in the editor in which the lines selected, or the caret's, were something else.
     */
    LocalHistoryWindow showSelection(EditorTab tab) {
        var editor = tab.editor();
        var last = editor.selectionEnd();
        // A selection up to the start of a line does not take the line in.
        var end = ((last.column() == 0) && editor.hasSelection()) ? last.line() : last.line() + 1;
        return open(tab.path(), new Lines(List.copyOf(tab.document().lines()), editor.selectionStart().line(), end));
    }

    /**
     * Lines of a text: from {@code start} up to {@code end}.
     */
    private value record Lines(List<String> text, int start, int end) {

        List<String> selected() {
            return text.subList(start, end);
        }

        /**
         * The lines another version of the text has in their place.
         */
        Lines in(List<String> other) {
            var map = TwoWayDiff.compare(other, text, WhitespaceMode.EXACT).lineMap();
            var from = Math.clamp((int) Math.floor(map.unmap(start)), 0, other.size());
            var to = Math.clamp((int) Math.ceil(map.unmap(end)), from, other.size());
            return new Lines(other, from, to);
        }
    }

    private LocalHistoryWindow open(Path at, Lines selection) {
        var root = frame.projectRoot();
        if ((root == null) || !at.toAbsolutePath().normalize().startsWith(root)) {
            frame.showMessage("Local history is of the project's files");
            return null;
        }
        if (!history.isOn()) {
            frame.showMessage("Local history is off: Settings › Background Work turns it on");
            return null;
        }
        var path = at.toAbsolutePath().normalize();
        var isFolder = Files.isDirectory(path);
        String title;
        if (path.equals(root)) {
            title = root.getFileName().toString();
        } else {
            title = frame.shorten(path) + ((selection == null) ? "" : ", lines " + (selection.start() + 1) + "–" + selection.end());
        }
        var window = new LocalHistoryWindow(path, isFolder, title, new Asking(path, selection));
        window.setVisible(true);
        return window;
    }

    /**
     * Asks for a name and gives it to how the project is now.
     */
    void putLabel(Runnable done) {
        var name = JOptionPane.showInputDialog(frame, "Name for how the project is now:", "Put Label", JOptionPane.PLAIN_MESSAGE);
        if ((name != null) && !name.isBlank()) {
            history.label(name.strip());
            done.run();
        }
    }

    private final class Asking implements LocalHistoryWindow.Actions {

        private final Path at;
        private final Lines selection;

        private Asking(Path at, Lines selection) {
            this.at = at;
            this.selection = selection;
        }

        @Override
        public void versions(Consumer<List<Moment>> answer) {
            history.ask(found -> (selection == null) ? found.moments(at) : ofSelection(found), answer);
        }

        /**
         * The versions in which the lines selected were not what they are in the one after.
         */
        private List<Moment> ofSelection(ProjectHistory found) throws IOException {
            var kept = new ArrayList<Moment>();
            var after = selection;
            for (var version : found.moments(at)) {
                var bytes = version.isLabel() ? null : found.contentAt(at, version);
                if (bytes == null) {
                    continue;
                }
                var here = after.in(linesOf(bytes));
                if (kept.isEmpty() || !here.selected().equals(after.selected())) {
                    kept.add(version);
                }
                after = here;
            }
            return kept;
        }

        @Override
        public void files(Moment version, Comparison comparison, Consumer<Map<Path, Difference>> answer) {
            history.ask(
                found -> (comparison == Comparison.NOW) ? found.differences(at, version) : found.changesOf(at, version),
                answer
            );
        }

        @Override
        public void sides(Path file, Moment version, Comparison comparison, Consumer<Sides> answer) {
            history.ask(found -> texts(found, file, version, comparison), texts -> {
                if (texts == null) {
                    answer.accept(null);
                    return;
                }
                var when = LocalHistoryWindow.time(version.time());
                var name = file.getFileName().toString();
                if (comparison == Comparison.BEFORE) {
                    var after = side(when + ", " + version.title(), name, texts.after());
                    answer.accept(new Sides(side("Before", name, texts.before()), after));
                    return;
                }
                // A file on its own is edited beside its past; one of many is not opened for being looked at.
                var now = file.equals(at) || frame.isOpen(file) ? frame.diffSide("Now", file) : side("Now", name, texts.after());
                answer.accept(new Sides(side(when, name, texts.before()), now));
            });
        }

        @Override
        public void putBack(Moment version, List<FileRow> files, Runnable done) {
            history.ask(found -> {
                var wanted = new LinkedHashMap<Path, Restored>();
                for (var row : files) {
                    var bytes = found.contentAt(row.file(), version);
                    wanted.put(row.file(), new Restored(bytes, row.difference() != Difference.ADDED));
                }
                return wanted;
            }, wanted -> restore(wanted, "Put back from " + LocalHistoryWindow.time(version.time()), done));
        }

        @Override
        public void undo(Moment version, Runnable done) {
            history.ask(found -> {
                var changes = new LinkedHashMap<Path, Undone>();
                var folder = Files.isDirectory(at) ? at : at.getParent();
                for (var entry : found.changesOf(folder, version).entrySet()) {
                    if (Files.isDirectory(at) || entry.getKey().equals(at)) {
                        var before = before(found, entry.getKey(), version);
                        changes.put(entry.getKey(), new Undone(entry.getValue(), before, found.contentAt(entry.getKey(), version)));
                    }
                }
                return changes;
            }, changes -> takeBack(changes, version, done));
        }

        @Override
        public void putLabel(Runnable done) {
            LocalHistoryTool.this.putLabel(done);
        }

        @Override
        public String shorten(Path file) {
            return frame.shorten(file);
        }
    }

    /**
     * What a file is to hold again, or, when it was not there, that it goes; {@code bytes} is null for one whose content is
     * not kept.
     */
    private value record Restored(byte[] bytes, boolean wasThere) {
    }

    /**
     * What a change did to a file: what it held before and after.
     */
    private value record Undone(Difference difference, byte[] before, byte[] after) {
    }

    private value record Texts(byte[] before, byte[] after) {
    }

    /**
     * What a file held at a version and after it, or before it and at it; null when that is not kept.
     */
    private static Texts texts(ProjectHistory found, Path file, Moment version, Comparison comparison) throws IOException {
        var at = found.contentAt(file, version);
        if (comparison == Comparison.BEFORE) {
            var before = before(found, file, version);
            return ((at == null) && (before == null)) ? null : new Texts(before, at);
        }
        var now = Files.isRegularFile(file) && (Files.size(file) <= ProjectHistory.MAX_FILE_BYTES) ? Files.readAllBytes(file) : null;
        return ((at == null) && (now == null)) ? null : new Texts(at, now);
    }

    /**
     * What a file held before the change that led to a version; null when it was not there.
     */
    private static byte[] before(ProjectHistory found, Path file, Moment version) throws IOException {
        var seen = false;
        for (var each : found.moments(file)) {
            if (seen && !each.isLabel()) {
                return found.contentAt(file, each);
            }
            seen = seen || (!each.isLabel() && (each.time() <= version.time()));
        }
        return null;
    }

    private static DiffFrame.Side side(String label, String name, byte[] bytes) {
        if (bytes == null) {
            return new Fixed(Version.of(label + " (not there)", name, ""));
        }
        try {
            return new Fixed(new Version(label, Document.decode(bytes), Path.of(name)));
        } catch (IOException _) {
            return new Fixed(Version.of(label + " (not text)", name, ""));
        }
    }

    private static List<String> linesOf(byte[] bytes) {
        try {
            return Document.splitLines(Document.decode(bytes).content());
        } catch (IOException _) {
            return Document.splitLines(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    /**
     * Writes files as they were and deletes those that were not there, once the user agrees.
     */
    private void restore(Map<Path, Restored> wanted, String cause, Runnable done) {
        var lost = wanted.entrySet().stream().filter(each -> each.getValue().wasThere() && (each.getValue().bytes() == null)).count();
        var deleted = wanted.values().stream().filter(each -> !each.wasThere()).count();
        var written = wanted.size() - lost - deleted;
        if (written + deleted == 0) {
            frame.showMessage("What the files held then is not kept: they are binary, or very large");
            return;
        }
        var question = new StringBuilder("Put back ").append(GitActions.count((int) written, "file")).append(" as it was");
        if (written != 1) {
            question.replace(question.length() - "it was".length(), question.length(), "they were");
        }
        if (deleted > 0) {
            question.append(", and delete ").append(GitActions.count((int) deleted, "file")).append(" made since");
        }
        question.append("?\nWhat is there now stays in the local history.");
        if (lost > 0) {
            question.append("\n").append(GitActions.count((int) lost, "file")).append(" cannot be put back: what it held is not kept.");
        }
        if (frame.ask("Local History", question.toString(), List.of("Put Back", "Cancel")) != 0) {
            return;
        }
        var contents = new LinkedHashMap<Path, byte[]>();
        for (var entry : wanted.entrySet()) {
            if (!entry.getValue().wasThere()) {
                contents.put(entry.getKey(), null);
            } else if (entry.getValue().bytes() != null) {
                contents.put(entry.getKey(), entry.getValue().bytes());
            }
        }
        write(contents, cause);
        done.run();
    }

    /**
     * Undoes a change: a file still as it left it becomes what it was before; of one changed since, only what the change
     * did is taken back, where nothing later touched the same lines.
     */
    private void takeBack(Map<Path, Undone> changes, Moment version, Runnable done) {
        var contents = new LinkedHashMap<Path, byte[]>();
        var kept = new ArrayList<String>();
        for (var entry : changes.entrySet()) {
            var file = entry.getKey();
            var change = entry.getValue();
            try {
                var now = Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
                if (Arrays.equals(now, change.after()) && ((change.before() != null) || (change.difference() == Difference.ADDED))) {
                    contents.put(file, change.before());
                    continue;
                }
                var merged = ((now == null) || (change.before() == null) || (change.after() == null)) ? null :
                    merge(change.after(), now, change.before());
                if (merged == null) {
                    kept.add(file.getFileName().toString());
                } else {
                    contents.put(file, merged);
                }
            } catch (IOException _) {
                kept.add(file.getFileName().toString());
            }
        }
        var left = kept.isEmpty() ? "" : String.join(", ", kept) + " changed in the same places since, and " +
            ((kept.size() == 1) ? "stays as it is." : "stay as they are.");
        if (contents.isEmpty()) {
            frame.showMessage(left.isEmpty() ? "There is nothing to undo" : left);
            return;
        }
        var question = "Undo “" + version.title() + "” in " + GitActions.count(contents.size(), "file") + "?\n" + left;
        if (frame.ask("Local History", question, List.of("Undo", "Cancel")) == 0) {
            write(contents, "Undid the change of " + LocalHistoryWindow.time(version.time()));
            done.run();
        }
    }

    /**
     * A text with the change from {@code base} to {@code theirs} made to it too; null when both change the same lines.
     */
    static byte[] merge(byte[] base, byte[] ours, byte[] theirs) throws IOException {
        var now = Document.decode(ours);
        var baseLines = linesOf(base);
        var ourLines = linesOf(ours);
        var theirLines = linesOf(theirs);
        var merged = new ArrayList<String>();
        for (var chunk : ThreeWayMerge.compute(baseLines, ourLines, theirLines, WhitespaceMode.EXACT)) {
            if (chunk.kind() == MergeChunk.Kind.CONFLICT) {
                return null;
            }
            var takesTheirs = chunk.changes(Side.THEIRS) && !chunk.changes(Side.OURS);
            merged.addAll(takesTheirs ?
                theirLines.subList(chunk.theirsStart(), chunk.theirsEnd()) :
                ourLines.subList(chunk.oursStart(), chunk.oursEnd()));
        }
        var separator = now.content().contains("\r\n") ? "\r\n" : "\n";
        return String.join(separator, merged).getBytes(now.charset());
    }

    /**
     * Writes files, or deletes those with null, telling the history why, and has the editors show it.
     */
    private void write(Map<Path, byte[]> contents, String cause) {
        var failed = new ArrayList<String>();
        for (var entry : contents.entrySet()) {
            var file = entry.getKey();
            frame.giveUpEdits(file);
            try {
                if (entry.getValue() == null) {
                    Files.deleteIfExists(file);
                } else {
                    Files.createDirectories(file.getParent());
                    Files.write(file, entry.getValue());
                }
            } catch (IOException e) {
                failed.add(file.getFileName() + " (" + e.getMessage() + ")");
            }
        }
        history.changedBy(contents.keySet(), cause);
        frame.reloadOpen(contents.keySet());
        frame.showMessage(failed.isEmpty() ? cause : "Could not write " + String.join(", ", failed));
    }
}
