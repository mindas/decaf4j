package decaf4j.analysis;

import decaf4j.models.Pos;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What a refactoring changes, worked out before anything is changed: the edits to each file, from the text it was worked
 * out from, a file to move (a class renamed or moved to another package goes to the file of its new name), and the
 * conflicts it found, which the user is shown before going on, as IntelliJ IDEA does: the errors javac finds in the
 * changed files that it did not find before, and what the refactoring could not do.
 */
public value record Refactoring(String title, List<FileChange> changes, List<String> conflicts) {

    public Refactoring {
        changes = List.copyOf(changes);
        conflicts = List.copyOf(conflicts);
    }

    /**
     * The same refactoring with more conflicts.
     */
    public Refactoring withConflicts(List<String> more) {
        var all = new ArrayList<>(conflicts);
        all.addAll(more);
        return new Refactoring(title, changes, all);
    }

    /**
     * How many files it changes or moves.
     */
    public int fileCount() {
        return changes.size();
    }

    /**
     * One file's changes: {@code edits} to {@code before}, which do not overlap, and the path it moves to, or null when
     * it stays; {@code created} when the file is a new one, whose {@code before} is empty.
     */
    public value record FileChange(Path file, String before, List<FileAnalysis.Edit> edits, Path movedTo, boolean created) {

        public FileChange {
            edits = List.copyOf(edits);
        }

        public FileChange(Path file, String before, List<FileAnalysis.Edit> edits, Path movedTo) {
            this(file, before, edits, movedTo, false);
        }

        /**
         * A new file with a text.
         */
        static FileChange creating(Path file, String text) {
            var start = new Pos(0, 0);
            return new FileChange(file, "", List.of(new FileAnalysis.Edit(start, start, text)), null, true);
        }

        /**
         * The text with the edits made.
         */
        public String after() {
            var lines = JavaAnalyzer.Lines.of(before);
            var ordered = new ArrayList<>(edits);
            ordered.sort(Comparator.comparing(FileAnalysis.Edit::start, Comparator.comparingInt(Pos::line).thenComparingInt(Pos::column)));
            var text = new StringBuilder();
            var at = 0;
            for (var edit : ordered) {
                var start = lines.offset(edit.start());
                text.append(before, at, start).append(edit.text());
                at = lines.offset(edit.end());
            }
            return text.append(before, at, before.length()).toString();
        }

        /**
         * Where the file is after the refactoring.
         */
        public Path target() {
            return (movedTo == null) ? file : movedTo;
        }
    }
}
