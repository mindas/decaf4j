package decaf4j.models;

import com.google.common.collect.Range;
import com.google.common.collect.RangeSet;
import com.google.common.collect.TreeRangeSet;
import java.util.List;
import java.util.TreeMap;

/**
 * Folding by indentation: which lines start a block that can be folded, which blocks are folded, and how the lines still
 * shown map to rows on screen. A block starts at a line followed by more deeply indented lines and takes them all in,
 * with the blank lines between them but not those after; the next line indented no deeper than its start (such as a
 * closing brace) ends it and stays shown. Folding a block hides all its lines but the first. In a Java file the imports
 * are a block too ({@link #importBlock}).
 *
 * <p>Folds follow the text: an edit above a fold moves it, and an edit among a fold's hidden lines unfolds it, so a
 * change is never hidden; the imports stay folded, as an import added or Optimize Imports would open them again and
 * again, unless the caret is among them. It listens to its document, so it must be added as a listener before anything that asks it
 * about rows when lines change. Identity class: it keeps the folds of one editor, and changes as they do.
 */
public final class Folds implements Document.Listener {

    private final Document document;
    private final int tabSize;

    /**
     * Whether the file's imports are a block.
     */
    private final boolean foldsImports;

    /**
     * For each line, the last line of the block it starts, or -1; null when the text changed since it was worked out.
     */
    private int[] ends;

    /**
     * The first line of the imports, or -1 when they are no block; as old as {@link #ends}.
     */
    private int importsStart = -1;

    /**
     * Whether the imports are folded, which they stay as edits change them.
     */
    private boolean importsFolded;

    /**
     * The folded blocks: their first lines, and their last lines when last worked out.
     */
    private final TreeMap<Integer, Integer> folded = new TreeMap<>();

    /**
     * The hidden lines, as ranges of lines; null when stale.
     */
    private RangeSet<Integer> hidden;

    /**
     * How many lines {@link #hidden} holds.
     */
    private int hiddenCount;

    public Folds(Document document, int tabSize) {
        this(document, tabSize, false);
    }

    /**
     * {@code foldsImports} says the text is Java's, whose imports are a block.
     */
    public Folds(Document document, int tabSize, boolean foldsImports) {
        this.document = document;
        this.tabSize = tabSize;
        this.foldsImports = foldsImports;
        document.addListener(this);
    }

    /**
     * The last line of the block {@code line} starts, or -1 when it starts none.
     */
    public int end(int line) {
        var all = ends();
        return ((line >= 0) && (line < all.length)) ? all[line] : -1;
    }

    public boolean isFolded(int line) {
        if (nothingFolded()) {
            return false;
        }
        validate();
        return folded.containsKey(line);
    }

    /**
     * Whether {@code line} is the first of the imports and they are folded.
     */
    public boolean isFoldedImports(int line) {
        return isFolded(line) && (line == importsStart);
    }

    /**
     * Folds the imports; false when the file has fewer than two.
     */
    public boolean foldImports() {
        ends();
        return (importsStart >= 0) && fold(importsStart);
    }

    /**
     * The first lines of the folded blocks, in order.
     */
    public List<Integer> folded() {
        validate();
        return List.copyOf(folded.keySet());
    }

    /**
     * Folds the block {@code line} starts; false when it starts none.
     */
    public boolean fold(int line) {
        var end = end(line);
        if (end < 0) {
            return false;
        }
        folded.put(line, end);
        if (line == importsStart) {
            importsFolded = true;
        }
        hidden = null;
        return true;
    }

    /**
     * Folds the innermost block around {@code line} (or starting at it) that is not folded yet, and returns its first
     * line; -1 when there is none.
     */
    public int foldAround(int line) {
        var all = ends();
        for (var start = Math.min(line, all.length - 1); start >= 0; start--) {
            if ((all[start] >= line) && !folded.containsKey(start)) {
                fold(start);
                return start;
            }
        }
        return -1;
    }

    /**
     * Unfolds the block {@code line} starts; false when it is not folded.
     */
    public boolean unfold(int line) {
        validate();
        if (folded.remove(line) == null) {
            return false;
        }
        if (line == importsStart) {
            importsFolded = false;
        }
        hidden = null;
        return true;
    }

    /**
     * Folds every block, those inside others too, so unfolding a block shows the blocks in it folded.
     */
    public void foldAll() {
        var all = ends();
        for (var line = 0; line < all.length; line++) {
            if (all[line] >= 0) {
                folded.put(line, all[line]);
            }
        }
        importsFolded = importsStart >= 0;
        hidden = null;
    }

    public void unfoldAll() {
        folded.clear();
        importsFolded = false;
        hidden = null;
    }

    /**
     * Unfolds every fold that hides {@code line}; false when none did.
     */
    public boolean reveal(int line) {
        if (nothingFolded()) {
            return false;
        }
        validate();
        var changed = false;
        for (var entry : List.copyOf(folded.entrySet())) {
            if ((entry.getKey() < line) && (entry.getValue() >= line)) {
                unfold(entry.getKey());
                changed = true;
            }
        }
        if (changed) {
            hidden = null;
        }
        return changed;
    }

    public boolean isHidden(int line) {
        return hiddenLines().contains(line);
    }

    /**
     * How many rows the lines shown take.
     */
    public int rowCount() {
        hiddenLines();
        return document.lineCount() - hiddenCount;
    }

    /**
     * The row a line is shown on; a hidden line is on the row of the fold that hides it.
     */
    public int rowOf(int line) {
        var before = 0;
        for (var range : hiddenLines().asRanges()) {
            if (range.lowerEndpoint() > line) {
                break;
            }
            if (line <= range.upperEndpoint()) {
                return (range.lowerEndpoint() - 1) - before;
            }
            before += size(range);
        }
        return line - before;
    }

    /**
     * The line shown on a row; past the last row, the last line shown.
     */
    public int lineAtRow(int row) {
        var line = Math.max(0, row);
        for (var range : hiddenLines().asRanges()) {
            if (range.lowerEndpoint() > line) {
                break;
            }
            line += size(range);
        }
        if (line >= document.lineCount()) {
            return lineAtRow(rowCount() - 1);
        }
        return line;
    }

    /**
     * The next line shown after {@code line}, or the line count when there is none.
     */
    public int nextShown(int line) {
        var next = line + 1;
        var range = hiddenLines().rangeContaining(next);
        return ((range != null) && (range.lowerEndpoint() == next)) ? range.upperEndpoint() + 1 : next;
    }

    /**
     * The line shown before {@code line}, or -1 when there is none.
     */
    public int previousShown(int line) {
        var row = rowOf(line);
        return (row == 0) ? -1 : lineAtRow(row - 1);
    }

    /**
     * Moves the folds with the lines: a fold above the edit stays, one below moves with it, and one whose hidden lines
     * or first line the edit reaches into is unfolded (an edit within its first line alone keeps it). Folded imports are
     * found again in the new text, wherever the edit was.
     */
    @Override
    public void linesChanged(int firstLine, int removedLines, int insertedLines) {
        ends = null;
        hidden = null;
        if (folded.isEmpty()) {
            return;
        }
        var lastEdited = firstLine + Math.max(removedLines, 1) - 1;
        var shift = insertedLines - removedLines;
        var moved = new TreeMap<Integer, Integer>();
        for (var entry : folded.entrySet()) {
            var start = entry.getKey();
            var end = entry.getValue();
            if (importsFolded && (start == importsStart)) {
                continue;
            }
            if (start < firstLine) {
                if (end < firstLine) {
                    moved.put(start, end);
                }
            } else if (start > lastEdited) {
                moved.put(start + shift, end + shift);
            } else if ((start == firstLine) && (removedLines == 1) && (insertedLines == 1)) {
                moved.put(start, end);
            }
        }
        folded.clear();
        folded.putAll(moved);
    }

    /**
     * Works the blocks out again if the text changed since, which drops folds whose line no longer starts a block.
     */
    private void validate() {
        ends();
    }

    /**
     * The blocks' ends, worked out again if the text changed since: folds whose line no longer starts a block are
     * dropped, and the others take their block's end as it is now.
     */
    private int[] ends() {
        if (ends == null) {
            ends = blocks(document.lines(), tabSize);
            hidden = null;
            importsStart = -1;
            var imports = foldsImports ? importBlock(document.lines()) : null;
            if (imports != null) {
                importsStart = imports.lowerEndpoint();
                ends[importsStart] = imports.upperEndpoint();
            }
            importsFolded = importsFolded && (imports != null);
            if (importsFolded) {
                folded.put(importsStart, ends[importsStart]);
            }
            for (var entry : List.copyOf(folded.entrySet())) {
                var start = entry.getKey();
                if ((start >= ends.length) || (ends[start] < 0)) {
                    folded.remove(start);
                } else {
                    folded.put(start, ends[start]);
                }
            }
        }
        return ends;
    }

    /**
     * The lines the folds hide, worked out again if they are stale: each fold hides the lines of its block after the
     * first, and a fold inside another one hides nothing more.
     */
    private RangeSet<Integer> hiddenLines() {
        // With nothing folded every line is shown, and the blocks need not be worked out.
        if (!nothingFolded()) {
            ends();
        }
        if (hidden == null) {
            var lines = TreeRangeSet.<Integer>create();
            for (var entry : folded.entrySet()) {
                if (entry.getValue() > entry.getKey()) {
                    lines.add(Range.closed(entry.getKey() + 1, entry.getValue()));
                }
            }
            hiddenCount = lines.asRanges().stream().mapToInt(Folds::size).sum();
            hidden = lines;
        }
        return hidden;
    }

    private boolean nothingFolded() {
        // Folded imports are not among the folds between an edit and the blocks being worked out again.
        return folded.isEmpty() && !importsFolded;
    }

    /**
     * The lines from a Java file's first import to its last, with the blank lines and comments between them, or null when
     * it has fewer than two lines of them. The imports end at the first line that is anything else.
     */
    static Range<Integer> importBlock(List<String> lines) {
        var first = -1;
        var last = -1;
        var inComment = false;
        for (var i = 0; i < lines.size(); i++) {
            var line = lines.get(i).strip();
            if (inComment) {
                inComment = !line.contains("*/");
            } else if (line.startsWith("/*")) {
                inComment = !line.contains("*/");
            } else if (line.startsWith("import ")) {
                first = (first < 0) ? i : first;
                last = i;
            } else if (!line.isEmpty() && !line.startsWith("//") && !((first < 0) && line.startsWith("package "))) {
                break;
            }
        }
        return (last > first) ? Range.closed(first, last) : null;
    }

    private static int size(Range<Integer> lines) {
        return (lines.upperEndpoint() - lines.lowerEndpoint()) + 1;
    }

    /**
     * For each line, the last line of the block it starts, or -1. Blank lines start no block and end none.
     */
    static int[] blocks(List<String> lines, int tabSize) {
        var ends = new int[lines.size()];
        var openLines = new int[lines.size()];
        var openIndents = new int[lines.size()];
        var open = 0;
        var previous = -1;
        for (var line = 0; line < lines.size(); line++) {
            ends[line] = -1;
            var indent = indentation(lines.get(line), tabSize);
            if (indent < 0) {
                continue;
            }
            while ((open > 0) && (openIndents[open - 1] >= indent)) {
                open--;
                close(ends, openLines[open], previous);
            }
            openLines[open] = line;
            openIndents[open] = indent;
            open++;
            previous = line;
        }
        while (open > 0) {
            open--;
            close(ends, openLines[open], previous);
        }
        return ends;
    }

    private static void close(int[] ends, int start, int lastInside) {
        if (lastInside > start) {
            ends[start] = lastInside;
        }
    }

    /**
     * How deep a line is indented, a tab reaching the next multiple of {@code tabSize}; -1 for a blank line.
     */
    private static int indentation(String line, int tabSize) {
        var width = 0;
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            if (c == ' ') {
                width++;
            } else if (c == '\t') {
                width += tabSize - (width % tabSize);
            } else {
                return width;
            }
        }
        return -1;
    }
}
