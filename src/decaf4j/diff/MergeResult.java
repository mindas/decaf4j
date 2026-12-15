package decaf4j.diff;

import decaf4j.models.Document;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The result of a three-way merge, as an editable document, and where each chunk of the merge sits in it.
 *
 * <p>The result starts as the base text, with the changes that do not conflict already applied if asked. A side's
 * change to a chunk can then be applied (replacing the chunk, or added after the other side's change in a conflict) or
 * ignored, a chunk can be put back to the base text, and the text can be edited freely.
 *
 * <p>The state of a chunk is read from its current text rather than remembered: it is applied when the text is that
 * side's version (or both versions one after the other), and edited when it is no version at all. So undo, redo and
 * typing always leave the states true. Only "ignored" is remembered, because text cannot show it.
 */
public final class MergeResult implements Document.Listener {

    /**
     * Where one side's change to a chunk stands.
     */
    public enum Status {

        /**
         * The side did not change this chunk.
         */
        NONE,

        /**
         * The change is waiting to be applied or ignored.
         */
        PENDING,

        /**
         * The change is in the result.
         */
        APPLIED,

        /**
         * The change was dismissed.
         */
        IGNORED
    }

    private final TextLines base;
    private final TextLines ours;
    private final TextLines theirs;
    private final List<MergeChunk> chunks;
    private final WhitespaceMode mode;
    private final Document document;
    private final List<Runnable> listeners = new ArrayList<>();

    /**
     * {@code starts[i]} is the result line where chunk {@code i} starts; the last entry is where the chunks end, before
     * the empty line left by the final line break.
     */
    private final int[] starts;
    private final boolean[][] ignored;
    private boolean applying;

    private int statusVersion = -1;
    private Status[][] statuses;
    private boolean[] edited;
    private int[][] chunkOfSideLine;
    private List<Map<Integer, int[]>> sideSpans;

    private MergeResult(TextLines base,
                        TextLines ours,
                        TextLines theirs,
                        List<MergeChunk> chunks,
                        WhitespaceMode mode,
                        boolean applyNonConflicting) {
        this.base = base;
        this.mode = mode;
        this.ours = ours;
        this.theirs = theirs;
        this.chunks = List.copyOf(chunks);
        starts = new int[chunks.size() + 1];
        ignored = new boolean[2][chunks.size()];
        var lines = new ArrayList<String>();
        for (var i = 0; i < chunks.size(); i++) {
            starts[i] = lines.size();
            lines.addAll(initialLines(chunks.get(i), applyNonConflicting));
        }
        starts[chunks.size()] = lines.size();
        var separator = ours.lineSeparator();
        var content = lines.isEmpty() ? "" : String.join(separator, lines) + separator;
        document = Document.fromText(new Document.Text(content, ours.charset(), ours.byteOrderMark()));
        document.addListener(this);
    }

    /**
     * Merges {@code ours} and {@code theirs}, both descended from {@code base}.
     */
    public static MergeResult create(TextLines base, TextLines ours, TextLines theirs, WhitespaceMode mode, boolean applyNonConflicting) {
        var chunks = ThreeWayMerge.compute(base.lines(), ours.lines(), theirs.lines(), mode);
        return new MergeResult(base, ours, theirs, chunks, mode, applyNonConflicting);
    }

    private List<String> initialLines(MergeChunk chunk, boolean applyNonConflicting) {
        return switch (chunk.kind()) {
            case UNCHANGED -> part(Side.OURS, chunk);
            case OURS, BOTH -> applyNonConflicting ? part(Side.OURS, chunk) : basePart(chunk);
            case THEIRS -> applyNonConflicting ? part(Side.THEIRS, chunk) : basePart(chunk);
            case CONFLICT -> basePart(chunk);
        };
    }

    public Document document() {
        return document;
    }

    public List<MergeChunk> chunks() {
        return chunks;
    }

    /**
     * Calls {@code listener} after every change to the result or to a chunk's state.
     */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public int resultStart(int chunk) {
        return starts[chunk];
    }

    public int resultEnd(int chunk) {
        return starts[chunk + 1];
    }

    /**
     * The chunk a result line belongs to, or -1 for the line after the last chunk.
     */
    public int chunkAtResultLine(int line) {
        if ((line < 0) || (line >= starts[chunks.size()])) {
            return -1;
        }
        var low = 0;
        var high = chunks.size() - 1;
        while (low < high) {
            var mid = (low + high + 1) >>> 1;
            if (starts[mid] <= line) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return low;
    }

    /**
     * The chunk a line of one side belongs to, or -1 for a line past the side's chunks.
     */
    public int chunkAtSideLine(Side side, int line) {
        if (chunkOfSideLine == null) {
            chunkOfSideLine = new int[2][];
            for (var each : Side.values()) {
                var owners = new int[sideLines(each).size()];
                Arrays.fill(owners, -1);
                for (var i = 0; i < chunks.size(); i++) {
                    Arrays.fill(owners, chunks.get(i).start(each), chunks.get(i).end(each), i);
                }
                chunkOfSideLine[each.ordinal()] = owners;
            }
        }
        var owners = chunkOfSideLine[side.ordinal()];
        return ((line >= 0) && (line < owners.length)) ? owners[line] : -1;
    }

    /**
     * The characters of a side's line that differ from the base line it was edited from, as (start, end) pairs; null
     * when the line is unchanged, new, or too different to pair with a base line.
     */
    public int[] changedSpans(Side side, int line) {
        if (sideSpans == null) {
            sideSpans = new ArrayList<>(List.of(new HashMap<>(), new HashMap<>()));
            for (var chunk : chunks) {
                for (var each : Side.values()) {
                    if (!chunk.changes(each)) {
                        continue;
                    }
                    var hunk = new Hunk(chunk.baseStart(), chunk.baseEnd(), chunk.start(each), chunk.end(each));
                    for (var pair : LinePairing.pair(base.lines(), sideLines(each), hunk, mode)) {
                        sideSpans.get(each.ordinal()).put(pair.right(), pair.changes().right());
                    }
                }
            }
        }
        return sideSpans.get(side.ordinal()).get(line);
    }

    public Status status(int chunk, Side side) {
        refreshStatuses();
        return statuses[side.ordinal()][chunk];
    }

    /**
     * Tells whether a chunk's text was edited by hand into something that is none of the versions.
     */
    public boolean isEdited(int chunk) {
        refreshStatuses();
        return edited[chunk];
    }

    /**
     * A chunk is resolved when it was edited by hand, or when no side's change to it is still pending.
     */
    public boolean isResolved(int chunk) {
        return isEdited(chunk) || ((status(chunk, Side.OURS) != Status.PENDING) && (status(chunk, Side.THEIRS) != Status.PENDING));
    }

    public int unresolvedCount() {
        var count = 0;
        for (var i = 0; i < chunks.size(); i++) {
            if (!isResolved(i)) {
                count++;
            }
        }
        return count;
    }

    public int conflictCount() {
        var count = 0;
        for (var chunk : chunks) {
            if (chunk.kind() == MergeChunk.Kind.CONFLICT) {
                count++;
            }
        }
        return count;
    }

    /**
     * Puts a side's change into the result. In a conflict whose other side is already applied, the change goes after it;
     * otherwise it replaces the chunk's text.
     */
    public void apply(int chunk, Side side) {
        var status = status(chunk, side);
        if ((status != Status.PENDING) && (status != Status.IGNORED)) {
            return;
        }
        var merge = chunks.get(chunk);
        var appending = (merge.kind() == MergeChunk.Kind.CONFLICT) && (status(chunk, side.other()) == Status.APPLIED);
        var lines = new ArrayList<String>();
        if (appending) {
            lines.addAll(resultLines(chunk));
        }
        lines.addAll(part(side, merge));
        ignored[side.ordinal()][chunk] = false;
        replace(chunk, lines);
    }

    /**
     * Tells whether a chunk can be put back to the base text: its text differs from the base, or a change to it was
     * ignored.
     */
    public boolean canRevert(int chunk) {
        if (chunks.get(chunk).kind() == MergeChunk.Kind.UNCHANGED) {
            return false;
        }
        return !resultLines(chunk).equals(basePart(chunks.get(chunk))) || ignored[0][chunk] || ignored[1][chunk];
    }

    /**
     * Puts a chunk back to the base text and forgets ignored changes, so both sides' changes to it are pending again.
     */
    public void revert(int chunk) {
        if (!canRevert(chunk)) {
            return;
        }
        ignored[0][chunk] = false;
        ignored[1][chunk] = false;
        if (resultLines(chunk).equals(basePart(chunks.get(chunk)))) {
            statusVersion = -1;
            fireChanged();
        } else {
            replace(chunk, basePart(chunks.get(chunk)));
        }
    }

    /**
     * Dismisses a side's change to a chunk without changing the text.
     */
    public void ignore(int chunk, Side side) {
        if (status(chunk, side) != Status.PENDING) {
            return;
        }
        ignored[side.ordinal()][chunk] = true;
        statusVersion = -1;
        fireChanged();
    }

    /**
     * Applies every pending change that does not conflict.
     */
    public void applyNonConflicting() {
        for (var i = 0; i < chunks.size(); i++) {
            if (chunks.get(i).kind() == MergeChunk.Kind.CONFLICT) {
                continue;
            }
            for (var side : Side.values()) {
                if (status(i, side) == Status.PENDING) {
                    apply(i, side);
                }
            }
        }
    }

    /**
     * Resolves every changed chunk with one side's version, ignoring the other side's changes.
     */
    public void acceptAll(Side side) {
        for (var i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            if (chunk.kind() == MergeChunk.Kind.UNCHANGED) {
                continue;
            }
            if (!resultLines(i).equals(part(side, chunk))) {
                replace(i, part(side, chunk));
            }
            ignored[side.ordinal()][i] = false;
            ignored[side.other().ordinal()][i] = chunk.changes(side.other()) && !sameText(chunk, side);
        }
        statusVersion = -1;
        fireChanged();
    }

    /**
     * Maps result lines to a side's lines, for scrolling them together.
     */
    public LineMap lineMap(Side side) {
        var from = new int[chunks.size() + 2];
        var to = new int[chunks.size() + 2];
        for (var i = 0; i < chunks.size(); i++) {
            from[i] = starts[i];
            to[i] = chunks.get(i).start(side);
        }
        from[chunks.size()] = starts[chunks.size()];
        to[chunks.size()] = sideLines(side).size();
        from[chunks.size() + 1] = document.lineCount();
        to[chunks.size() + 1] = sideLines(side).size() + (document.lineCount() - starts[chunks.size()]);
        return new LineMap(from, to);
    }

    /**
     * Writes the result in our side's encoding and line separator, ending with a line break if our side did.
     */
    public void save(Path file) throws IOException {
        document.save(file, ours.finalLineBreak());
    }

    @Override
    public void linesChanged(int firstLine, int removedLines, int insertedLines) {
        statusVersion = -1;
        if (applying) {
            return;
        }
        // A typed edit moves the chunk boundaries after it; boundaries inside replaced lines close up on what replaced them.
        var shift = insertedLines - removedLines;
        var editEnd = firstLine + removedLines;
        for (var i = 0; i < starts.length; i++) {
            var start = starts[i];
            if (start <= firstLine) {
                continue;
            }
            starts[i] = (start >= editEnd) ? start + shift : Math.min(start, firstLine + insertedLines);
        }
        fireChanged();
    }

    /**
     * Replaces a chunk's lines in the result as one undoable edit.
     */
    private void replace(int chunk, List<String> lines) {
        var separator = "\n";
        applying = true;
        try {
            if ((starts[chunks.size()] >= document.lineCount()) || !document.line(document.lineCount() - 1).isEmpty()) {
                // Keep an empty last line after the chunks, so that every chunk ends at the start of a line.
                document.replace(document.end(), document.end(), separator, document.end());
            }
            var start = starts[chunk];
            var end = starts[chunk + 1];
            var text = lines.isEmpty() ? "" : String.join(separator, lines) + separator;
            document.replace(new Pos(start, 0), new Pos(end, 0), text, new Pos(start, 0));
            var shift = lines.size() - (end - start);
            for (var i = chunk + 1; i < starts.length; i++) {
                starts[i] += shift;
            }
        } finally {
            applying = false;
        }
        statusVersion = -1;
        fireChanged();
    }

    private void refreshStatuses() {
        if (statusVersion == document.version()) {
            return;
        }
        statuses = new Status[2][chunks.size()];
        edited = new boolean[chunks.size()];
        for (var i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            if (chunk.kind() == MergeChunk.Kind.UNCHANGED) {
                statuses[0][i] = Status.NONE;
                statuses[1][i] = Status.NONE;
                continue;
            }
            var current = resultLines(i);
            var oursPart = part(Side.OURS, chunk);
            var theirsPart = part(Side.THEIRS, chunk);
            var isOurs = current.equals(oursPart);
            var isTheirs = current.equals(theirsPart);
            var isBoth = current.equals(joined(oursPart, theirsPart)) || current.equals(joined(theirsPart, oursPart));
            edited[i] = !isOurs && !isTheirs && !isBoth && !current.equals(basePart(chunk));
            for (var side : Side.values()) {
                Status status;
                if (!chunk.changes(side)) {
                    status = Status.NONE;
                } else if (ignored[side.ordinal()][i]) {
                    status = Status.IGNORED;
                } else {
                    boolean applied;
                    if (chunk.kind() == MergeChunk.Kind.BOTH) {
                        applied = isOurs || isTheirs;
                    } else if (side == Side.OURS) {
                        applied = isBoth || isOurs;
                    } else {
                        applied = isBoth || isTheirs;
                    }
                    status = applied ? Status.APPLIED : Status.PENDING;
                }
                statuses[side.ordinal()][i] = status;
            }
        }
        statusVersion = document.version();
    }

    private boolean sameText(MergeChunk chunk, Side side) {
        return part(side, chunk).equals(part(side.other(), chunk));
    }

    private List<String> resultLines(int chunk) {
        return new ArrayList<>(document.lines().subList(starts[chunk], starts[chunk + 1]));
    }

    private List<String> part(Side side, MergeChunk chunk) {
        return sideLines(side).subList(chunk.start(side), chunk.end(side));
    }

    private List<String> basePart(MergeChunk chunk) {
        return base.lines().subList(chunk.baseStart(), chunk.baseEnd());
    }

    private List<String> sideLines(Side side) {
        return (side == Side.OURS) ? ours.lines() : theirs.lines();
    }

    private static List<String> joined(List<String> first, List<String> second) {
        var lines = new ArrayList<String>(first.size() + second.size());
        lines.addAll(first);
        lines.addAll(second);
        return lines;
    }

    private void fireChanged() {
        for (var listener : listeners) {
            listener.run();
        }
    }
}
