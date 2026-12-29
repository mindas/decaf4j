package decaf4j.models;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

/**
 * The text of an open file, held as a list of lines, with undo and redo. Every change is a replacement of a range by
 * new text, and listeners hear which lines were replaced, so the highlighter only re-lexes what changed.
 */
public final class Document {

    /**
     * Told that the lines from {@code firstLine} on, {@code removedLines} of them, were replaced by {@code insertedLines}.
     */
    public interface Listener {
        void linesChanged(int firstLine, int removedLines, int insertedLines);

        /**
         * Told, before {@link #linesChanged}, exactly what was replaced: the text from {@code start} to {@code end}, by text
         * that now ends at {@code newEnd}.
         */
        default void replaced(Pos start, Pos end, Pos newEnd) {
        }
    }

    /**
     * File content as read from disk.
     */
    public value record Text(String content, Charset charset, boolean byteOrderMark) {
    }

    /**
     * The lines {@link #reload} replaced: from {@code firstLine} on, {@code removedLines} of them, by
     * {@code insertedLines}.
     */
    public value record Reloaded(int firstLine, int removedLines, int insertedLines) {
    }

    /**
     * A change to make together with others, as one step that undo takes back: the text from {@code start} to
     * {@code end} replaced by {@code text}.
     */
    public value record Change(Pos start, Pos end, String text) {
    }

    /**
     * An undoable edit. Deliberately not a value record: {@link #isModified} asks whether the edit on top of the undo
     * stack is the very one that was there at the last save, and two identical edits are still different edits.
     * {@code parts}, when not null, are the replacements of a {@link #replaceAll}, in the order they were made, and the
     * edit's own range is unused. {@code before} and {@code after} are the carets around an edit made at several, else
     * null.
     */
    private record Edit(Pos start,
                        String removed,
                        String inserted,
                        Pos caretBefore,
                        Pos caretAfter,
                        long time,
                        List<Edit> parts,
                        List<Selection> before,
                        List<Selection> after) {

        Edit(Pos start, String removed, String inserted, Pos caretBefore, Pos caretAfter, long time, List<Edit> parts) {
            this(start, removed, inserted, caretBefore, caretAfter, time, parts, null, null);
        }
    }

    private static final int MAX_UNDO = 1000;
    private static final long MERGE_WINDOW_MS = 2000;
    private static final int BINARY_PROBE_BYTES = 8000;

    private final List<String> lines;
    private String lineSeparator;
    private Charset charset;
    private boolean byteOrderMark;
    private final List<Listener> listeners = new ArrayList<>();
    private final Deque<Edit> undoStack = new ArrayDeque<>();
    private final Deque<Edit> redoStack = new ArrayDeque<>();
    private int version;
    private Edit savedEdit;

    /**
     * The carets to put back after the last undo or redo, when its edit was made at several; else null.
     */
    private List<Selection> restored;

    private Document(List<String> lines, String lineSeparator, Charset charset, boolean byteOrderMark) {
        this.lines = lines;
        this.lineSeparator = lineSeparator;
        this.charset = charset;
        this.byteOrderMark = byteOrderMark;
    }

    public static Document load(Path file) throws IOException {
        return fromText(readText(file));
    }

    public static Document fromText(Text text) {
        var separator = text.content().contains("\r\n") ? "\r\n" : "\n";
        return new Document(splitLines(text.content()), separator, text.charset(), text.byteOrderMark());
    }

    /**
     * Reads a text file as UTF-8, falling back to ISO-8859-1 when it is not valid UTF-8; refuses binary files.
     */
    public static Text readText(Path file) throws IOException {
        return decode(Files.readAllBytes(file));
    }

    /**
     * Decodes a file's bytes as {@link #readText} does: UTF-8 with or without a byte order mark, else ISO-8859-1. Throws
     * when the bytes look binary.
     */
    public static Text decode(byte[] bytes) throws IOException {
        for (var i = 0; i < Math.min(bytes.length, BINARY_PROBE_BYTES); i++) {
            if (bytes[i] == 0) {
                throw new IOException("it looks like a binary file");
            }
        }
        try {
            var content = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
            if (content.startsWith("﻿")) {
                return new Text(content.substring(1), StandardCharsets.UTF_8, true);
            }
            return new Text(content, StandardCharsets.UTF_8, false);
        } catch (CharacterCodingException _) {
            return new Text(new String(bytes, StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1, false);
        }
    }

    public static List<String> splitLines(String content) {
        var normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        return new ArrayList<>(List.of(normalized.split("\n", -1)));
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    /**
     * Stops telling a listener about changes, as when a view of a document that outlives it goes away.
     */
    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public int lineCount() {
        return lines.size();
    }

    public String line(int index) {
        return lines.get(index);
    }

    public List<String> lines() {
        return Collections.unmodifiableList(lines);
    }

    /**
     * Grows by one on every change, so caches can tell whether they are stale.
     */
    public int version() {
        return version;
    }

    /**
     * Tells whether the text differs from the last save: true unless the newest undo step is the one that was saved.
     */
    public boolean isModified() {
        return undoStack.peek() != savedEdit;
    }

    public String charsetName() {
        return charset.name();
    }

    public String lineSeparatorName() {
        return lineSeparator.equals("\r\n") ? "CRLF" : "LF";
    }

    public Pos end() {
        var last = lines.size() - 1;
        return new Pos(last, lines.get(last).length());
    }

    public Pos clamp(Pos pos) {
        var line = Math.max(0, Math.min(lines.size() - 1, pos.line()));
        var column = Math.max(0, Math.min(lines.get(line).length(), pos.column()));
        return new Pos(line, column);
    }

    public String text(Pos start, Pos end) {
        if (start.line() == end.line()) {
            return lines.get(start.line()).substring(start.column(), end.column());
        }
        var text = new StringBuilder(lines.get(start.line()).substring(start.column()));
        for (var line = start.line() + 1; line < end.line(); line++) {
            text.append('\n').append(lines.get(line));
        }
        return text.append('\n').append(lines.get(end.line()), 0, end.column()).toString();
    }

    /**
     * Replaces the text between two positions and returns the position after the new text. Consecutive typed characters
     * are merged into one undo step.
     */
    public Pos replace(Pos start, Pos end, String text, Pos caretBefore) {
        var inserted = text.replace("\r\n", "\n").replace('\r', '\n');
        var removed = text(start, end);
        if (removed.isEmpty() && inserted.isEmpty()) {
            return start;
        }
        var newEnd = apply(start, end, inserted);
        var now = System.currentTimeMillis();
        var last = undoStack.peek();
        if (canMerge(last, start, removed, inserted, now)) {
            undoStack.pop();
            undoStack.push(new Edit(last.start(), "", last.inserted() + inserted, last.caretBefore(), newEnd, now, null));
        } else {
            undoStack.push(new Edit(start, removed, inserted, caretBefore, newEnd, now, null));
            if (undoStack.size() > MAX_UNDO) {
                undoStack.removeLast();
            }
        }
        redoStack.clear();
        return newEnd;
    }

    /**
     * Makes several changes as one step that undo takes back, and returns where {@code caret} is after them: moved with
     * the text around it, or to the end of a change's new text when it was inside what the change replaced. The changes'
     * positions are in the text as it is now, and their ranges do not overlap. Listeners hear of each change on its own,
     * so what follows lines (breakpoints, folds) moves with them.
     */
    public Pos replaceAll(List<Change> changes, Pos caret) {
        var ordered = new ArrayList<Change>();
        for (var change : changes) {
            var text = change.text().replace("\r\n", "\n").replace('\r', '\n');
            if (!text.equals(text(change.start(), change.end()))) {
                ordered.add(new Change(change.start(), change.end(), text));
            }
        }
        if (ordered.isEmpty()) {
            return caret;
        }
        // From the last to the first, so the positions of those still to make stay right.
        ordered.sort((a, b) -> compare(b.start(), a.start()));
        for (var i = 1; i < ordered.size(); i++) {
            if (compare(ordered.get(i).end(), ordered.get(i - 1).start()) > 0) {
                throw new IllegalArgumentException("Changes overlap at " + ordered.get(i).end());
            }
        }
        var now = System.currentTimeMillis();
        var parts = new ArrayList<Edit>();
        var moved = caret;
        for (var change : ordered) {
            var removed = text(change.start(), change.end());
            var newEnd = apply(change.start(), change.end(), change.text());
            parts.add(new Edit(change.start(), removed, change.text(), null, newEnd, now, null));
            moved = moved(moved, change.start(), change.end(), newEnd);
        }
        undoStack.push(new Edit(ordered.getLast().start(), "", "", caret, moved, now, List.copyOf(parts)));
        if (undoStack.size() > MAX_UNDO) {
            undoStack.removeLast();
        }
        redoStack.clear();
        return moved;
    }

    /**
     * Makes a change at each of several carets as one step that undo takes back, and returns where the carets are after it:
     * each after its change's new text, with nothing selected. {@code changes} has one change for each of {@code carets}, or
     * null for a caret that changes nothing; those that overlap are left out but for the first. {@code typed} when it is a
     * character typed, which becomes one step with those typed just before.
     */
    public List<Selection> replaceEach(List<Selection> carets, List<Change> changes, boolean typed) {
        var made = new ArrayList<Change>();
        for (var change : changes) {
            if (change != null) {
                made.add(new Change(change.start(), change.end(), change.text().replace("\r\n", "\n").replace('\r', '\n')));
            }
        }
        made.sort((a, b) -> compare(a.start(), b.start()));
        for (var i = made.size() - 1; i > 0; i--) {
            var overlaps = compare(made.get(i).start(), made.get(i - 1).end()) < 0;
            if (overlaps || made.get(i).equals(made.get(i - 1))) {
                made.remove(i);
            }
        }
        var after = new ArrayList<Selection>();
        for (var i = 0; i < carets.size(); i++) {
            var change = changes.get(i);
            // Where a change starts, moved by those before it, and past its own text.
            var before = made.stream().filter(each -> (change == null) || (compare(each.start(), change.start()) < 0)).toList();
            if (change == null) {
                after.add(new Selection(movedBy(before, carets.get(i).anchor()), movedBy(before, carets.get(i).caret())));
            } else {
                var text = change.text().replace("\r\n", "\n").replace('\r', '\n');
                after.add(Selection.at(endOf(movedBy(before, change.start()), text)));
            }
        }
        if (made.isEmpty()) {
            return after;
        }
        var now = System.currentTimeMillis();
        var parts = new ArrayList<Edit>();
        for (var change : made.reversed()) {
            var removed = text(change.start(), change.end());
            var newEnd = apply(change.start(), change.end(), change.text());
            parts.add(new Edit(change.start(), removed, change.text(), null, newEnd, now, null));
        }
        var last = undoStack.peek();
        var before = List.copyOf(carets);
        var goesOn = typed &&
            (last != null) &&
            (last != savedEdit) &&
            (last.after() != null) &&
            last.after().equals(before) &&
            ((now - last.time()) < MERGE_WINDOW_MS);
        if (goesOn) {
            undoStack.pop();
            parts.addAll(0, last.parts());
            before = last.before();
        }
        // A step typing may go on from says so by the carets it left, which another kind of edit leaves out of its time.
        var time = typed ? now : 0;
        undoStack.push(
            new Edit(
                before.getFirst().caret(),
                "",
                "",
                before.getFirst().caret(),
                after.getFirst().caret(),
                time,
                List.copyOf(parts),
                before,
                List.copyOf(after)
            )
        );
        if (undoStack.size() > MAX_UNDO) {
            undoStack.removeLast();
        }
        redoStack.clear();
        return after;
    }

    /**
     * The carets to put back after the last {@link #undo} or {@link #redo}, when its change was made at several; else null.
     */
    public List<Selection> restored() {
        return restored;
    }

    /**
     * Undoes the last change and returns where the caret was before it, or null when there is nothing to undo.
     */
    public Pos undo() {
        var edit = undoStack.poll();
        if (edit == null) {
            return null;
        }
        if (edit.parts() != null) {
            for (var part : edit.parts().reversed()) {
                apply(part.start(), endOf(part.start(), part.inserted()), part.removed());
            }
        } else {
            apply(edit.start(), endOf(edit.start(), edit.inserted()), edit.removed());
        }
        redoStack.push(edit);
        restored = edit.before();
        return edit.caretBefore();
    }

    /**
     * Redoes the last undone change and returns where the caret was after it, or null when there is nothing to redo.
     */
    public Pos redo() {
        var edit = redoStack.poll();
        if (edit == null) {
            return null;
        }
        if (edit.parts() != null) {
            for (var part : edit.parts()) {
                apply(part.start(), endOf(part.start(), part.removed()), part.inserted());
            }
        } else {
            apply(edit.start(), endOf(edit.start(), edit.removed()), edit.inserted());
        }
        undoStack.push(edit);
        restored = edit.after();
        return edit.caretAfter();
    }

    /**
     * The whole text as {@link #save(Path)} writes it: the file's own line separator and byte order mark.
     */
    public String text() {
        var content = String.join(lineSeparator, lines);
        return byteOrderMark ? "\uFEFF" + content : content;
    }

    /**
     * Saves the text and returns the bytes written.
     */
    public byte[] save(Path file) throws IOException {
        return save(file, true);
    }

    /**
     * Saves the text and returns the bytes written; when {@code finalLineBreak} is false, a line break at the very end is
     * left out. Refuses text the file's charset cannot hold.
     */
    public byte[] save(Path file, boolean finalLineBreak) throws IOException {
        var kept = lines;
        if (!finalLineBreak && (lines.size() > 1) && lines.getLast().isEmpty()) {
            kept = lines.subList(0, lines.size() - 1);
        }
        var content = String.join(lineSeparator, kept);
        if (byteOrderMark) {
            content = "﻿" + content;
        }
        var encoded = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(content));
        var bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        Files.write(file, bytes);
        savedEdit = undoStack.peek();
        return bytes;
    }

    /**
     * Takes the text the file has now, after something else changed it, and counts as saved: only the lines that differ
     * are replaced, as one change that undo takes back, and the line separator, charset and byte order mark become the
     * file's. Returns the lines replaced, or null when the text was the same.
     */
    public Reloaded reload(Text text) {
        var fresh = splitLines(text.content());
        lineSeparator = text.content().contains("\r\n") ? "\r\n" : "\n";
        charset = text.charset();
        byteOrderMark = text.byteOrderMark();
        if (lines.equals(fresh)) {
            savedEdit = undoStack.peek();
            return null;
        }
        // At least one line of each is replaced, so the change always has lines to start and end on.
        var shorter = Math.min(lines.size(), fresh.size());
        var prefix = 0;
        while ((prefix < (shorter - 1)) && lines.get(prefix).equals(fresh.get(prefix))) {
            prefix++;
        }
        var suffix = 0;
        while ((suffix < (shorter - 1 - prefix)) && lines.get(lines.size() - 1 - suffix).equals(fresh.get(fresh.size() - 1 - suffix))) {
            suffix++;
        }
        var lastLine = lines.size() - 1 - suffix;
        var start = new Pos(prefix, 0);
        var end = new Pos(lastLine, lines.get(lastLine).length());
        var removed = text(start, end);
        var inserted = String.join("\n", fresh.subList(prefix, fresh.size() - suffix));
        var newEnd = apply(start, end, inserted);
        undoStack.push(new Edit(start, removed, inserted, start, newEnd, System.currentTimeMillis(), null));
        if (undoStack.size() > MAX_UNDO) {
            undoStack.removeLast();
        }
        redoStack.clear();
        savedEdit = undoStack.peek();
        return new Reloaded(prefix, lastLine - prefix + 1, fresh.size() - suffix - prefix);
    }

    private boolean canMerge(Edit last, Pos start, String removed, String inserted, long now) {
        return (last != null) &&
            (last.parts() == null) &&
            (last != savedEdit) &&
            removed.isEmpty() &&
            last.removed().isEmpty() &&
            (inserted.length() == 1) &&
            !inserted.equals("\n") &&
            !last.inserted().contains("\n") &&
            endOf(last.start(), last.inserted()).equals(start) &&
            ((now - last.time()) < MERGE_WINDOW_MS);
    }

    private Pos apply(Pos start, Pos end, String text) {
        var prefix = lines.get(start.line()).substring(0, start.column());
        var suffix = lines.get(end.line()).substring(end.column());
        var parts = text.split("\n", -1);
        var replacement = new ArrayList<String>(parts.length);
        for (var i = 0; i < parts.length; i++) {
            var part = parts[i];
            if (i == 0) {
                part = prefix + part;
            }
            if (i == parts.length - 1) {
                part = part + suffix;
            }
            replacement.add(part);
        }
        var removedLines = end.line() - start.line() + 1;
        lines.subList(start.line(), end.line() + 1).clear();
        lines.addAll(start.line(), replacement);
        version++;
        var lastPart = parts[parts.length - 1];
        var column = (parts.length == 1) ? start.column() + lastPart.length() : lastPart.length();
        var newEnd = new Pos(start.line() + parts.length - 1, column);
        for (var listener : listeners) {
            listener.replaced(start, end, newEnd);
        }
        for (var listener : listeners) {
            listener.linesChanged(start.line(), removedLines, parts.length);
        }
        return newEnd;
    }

    /**
     * Where {@code pos} is after {@code changes}, as {@link #replaceAll} moves its caret: for a selection's other end.
     */
    public static Pos movedBy(List<Change> changes, Pos pos) {
        var ordered = new ArrayList<>(changes);
        ordered.sort((a, b) -> compare(b.start(), a.start()));
        var moved = pos;
        for (var change : ordered) {
            var text = change.text().replace("\r\n", "\n").replace('\r', '\n');
            moved = moved(moved, change.start(), change.end(), endOf(change.start(), text));
        }
        return moved;
    }

    /**
     * Where {@code pos} is after the text from {@code start} to {@code end} became text ending at {@code newEnd}.
     */
    private static Pos moved(Pos pos, Pos start, Pos end, Pos newEnd) {
        if (compare(pos, start) <= 0) {
            return pos;
        }
        if (compare(pos, end) < 0) {
            return newEnd;
        }
        if (pos.line() == end.line()) {
            return new Pos(newEnd.line(), newEnd.column() + (pos.column() - end.column()));
        }
        return new Pos(pos.line() + (newEnd.line() - end.line()), pos.column());
    }

    private static int compare(Pos a, Pos b) {
        return (a.line() != b.line()) ? Integer.compare(a.line(), b.line()) : Integer.compare(a.column(), b.column());
    }

    private static Pos endOf(Pos start, String text) {
        var lastBreak = text.lastIndexOf('\n');
        if (lastBreak < 0) {
            return new Pos(start.line(), start.column() + text.length());
        }
        var breaks = (int) text.chars().filter(c -> c == '\n').count();
        return new Pos(start.line() + breaks, text.length() - lastBreak - 1);
    }
}
