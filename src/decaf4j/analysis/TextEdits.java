package decaf4j.analysis;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The edits a refactoring makes to one file's text, by offsets, turned into a {@link Refactoring.FileChange}. Edits
 * must not overlap; insertions at the same offset keep the order they were made in.
 */
final class TextEdits {

    private value record Edit(int start, int end, String text, int order) {
    }

    private final String text;
    private final List<Edit> edits = new ArrayList<>();

    TextEdits(String text) {
        this.text = text;
    }

    String text() {
        return text;
    }

    void replace(int start, int end, String with) {
        if ((start < 0) || (end < start) || (end > text.length())) {
            throw new IllegalStateException("an edit outside the text: " + start + "-" + end);
        }
        edits.add(new Edit(start, end, with, edits.size()));
    }

    void insert(int at, String with) {
        replace(at, at, with);
    }

    boolean isEmpty() {
        return edits.isEmpty();
    }

    /**
     * The file's change, moved to {@code movedTo} (null to stay); throws {@link IllegalStateException} when edits
     * overlap.
     */
    Refactoring.FileChange change(Path file, Path movedTo) {
        var ordered = new ArrayList<>(edits);
        ordered.sort(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end).thenComparingInt(Edit::order));
        // Insertions at one offset become one edit, so that the editor makes them in their order.
        var merged = new ArrayList<Edit>();
        for (var edit : ordered) {
            var previous = merged.isEmpty() ? null : merged.getLast();
            if ((previous != null) && (previous.start() == previous.end()) && (previous.start() == edit.start())) {
                merged.set(merged.size() - 1, new Edit(edit.start(), edit.end(), previous.text() + edit.text(), previous.order()));
            } else {
                merged.add(edit);
            }
        }
        var lines = JavaAnalyzer.Lines.of(text);
        var result = new ArrayList<FileAnalysis.Edit>();
        var last = 0;
        for (var edit : merged) {
            if (edit.start() < last) {
                throw new IllegalStateException("two edits overlap at " + lines.pos(edit.start()));
            }
            last = edit.end();
            result.add(new FileAnalysis.Edit(lines.pos(edit.start()), lines.pos(edit.end()), edit.text()));
        }
        return new Refactoring.FileChange(file, text, result, movedTo);
    }
}
