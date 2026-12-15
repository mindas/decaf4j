package decaf4j.models;

import java.util.Arrays;
import java.util.List;

/**
 * A document's lines as one text, joined by {@code \n}, and the way between offsets in that text and positions: what a
 * search over the whole text needs to show its matches in the editor.
 */
public final class LineOffsets {

    private final String text;
    private final int[] starts;

    private LineOffsets(String text, int[] starts) {
        this.text = text;
        this.starts = starts;
    }

    public static LineOffsets of(List<String> lines) {
        var starts = new int[lines.size()];
        var offset = 0;
        for (var i = 0; i < lines.size(); i++) {
            starts[i] = offset;
            offset += lines.get(i).length() + 1;
        }
        return new LineOffsets(String.join("\n", lines), starts);
    }

    public String text() {
        return text;
    }

    /**
     * The position of an offset; an offset past the end is the end.
     */
    public Pos pos(int offset) {
        var found = Arrays.binarySearch(starts, offset);
        var line = (found >= 0) ? found : (-found - 2);
        line = Math.max(0, line);
        var column = Math.min(offset - starts[line], text.length() - starts[line]);
        return new Pos(line, Math.max(0, column));
    }

    /**
     * The offset of a position.
     */
    public int offset(Pos pos) {
        var line = Math.clamp(pos.line(), 0, starts.length - 1);
        return Math.min(starts[line] + pos.column(), text.length());
    }
}
