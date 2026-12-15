package decaf4j.terminal;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * One line of a terminal's screen or scrollback: a character and a look ({@link Style}) for each cell, the hyperlink a
 * cell belongs to, and whether the line was wrapped onto the next one because it was full (so copying joins them).
 *
 * <p>A cell holds a code point, or {@link #BLANK} when nothing was written there, or {@link #WIDE_TAIL} when it is the
 * second half of a wide character in the cell before. A character with combining marks after it keeps them all in a
 * cluster, by column.
 *
 * <p>A line changes as the program writes to it, and the screen keeps and moves the line itself, so this is not a value
 * class: its identity is the line's.
 */
public final class Line {

    public static final int BLANK = 0;

    public static final int WIDE_TAIL = -1;

    private int[] codes;
    private long[] styles;
    private int[] links;
    private Map<Integer, String> clusters;
    private boolean wrapped;

    Line(int columns, long fill) {
        codes = new int[columns];
        styles = new long[columns];
        Arrays.fill(styles, fill);
    }

    private Line(Line other) {
        codes = other.codes.clone();
        styles = other.styles.clone();
        links = (other.links == null) ? null : other.links.clone();
        clusters = (other.clusters == null) ? null : new HashMap<>(other.clusters);
        wrapped = other.wrapped;
    }

    Line copy() {
        return new Line(this);
    }

    public int length() {
        return codes.length;
    }

    public int code(int column) {
        return codes[column];
    }

    public long style(int column) {
        return styles[column];
    }

    /**
     * The hyperlink the cell belongs to, as {@link Terminal#hyperlink} numbers it; 0 for none.
     */
    public int link(int column) {
        return (links == null) ? 0 : links[column];
    }

    /**
     * What the cell shows: its character with any combining marks; a space for a blank cell, nothing for a wide
     * character's second half.
     */
    public String text(int column) {
        var code = codes[column];
        if (code == WIDE_TAIL) {
            return "";
        }
        if (code == BLANK) {
            return " ";
        }
        if (clusters != null) {
            var cluster = clusters.get(column);
            if (cluster != null) {
                return cluster;
            }
        }
        return Character.toString(code);
    }

    /**
     * Whether the cell's character has combining marks after it, kept as a cluster.
     */
    public boolean hasCluster(int column) {
        return (clusters != null) && clusters.containsKey(column);
    }

    public boolean isWrapped() {
        return wrapped;
    }

    void setWrapped(boolean wrapped) {
        this.wrapped = wrapped;
    }

    /**
     * The text of columns {@code from} to {@code to} (exclusive), wide characters once, blank cells as spaces.
     */
    public String text(int from, int to) {
        var text = new StringBuilder();
        for (var column = Math.max(0, from); column < Math.min(to, codes.length); column++) {
            text.append(text(column));
        }
        return text.toString();
    }

    /**
     * The text of the whole line without the blanks at its end.
     */
    public String text() {
        return text(0, codes.length).stripTrailing();
    }

    void set(int column, int code, long style, int link) {
        codes[column] = code;
        styles[column] = style;
        if (clusters != null) {
            clusters.remove(column);
        }
        if ((link != 0) || (links != null)) {
            if (links == null) {
                links = new int[codes.length];
            }
            links[column] = link;
        }
    }

    /**
     * Adds a combining mark to the character in {@code column}.
     */
    void combine(int column, int codePoint) {
        var code = codes[column];
        if (code == WIDE_TAIL && (column > 0)) {
            column--;
            code = codes[column];
        }
        if ((code == BLANK) || (code == WIDE_TAIL)) {
            return;
        }
        if (clusters == null) {
            clusters = new HashMap<>();
        }
        clusters.merge(column, Character.toString(code) + Character.toString(codePoint), (old, _) -> old + Character.toString(codePoint));
    }

    /**
     * Makes the halves of a wide character that {@code column} cuts through blank, before the cell is written over.
     */
    void splitWide(int column, long fill) {
        if ((column < 0) || (column >= codes.length)) {
            return;
        }
        if ((codes[column] == WIDE_TAIL) && (column > 0)) {
            set(column - 1, BLANK, fill, 0);
            set(column, BLANK, fill, 0);
        }
        if ((column + 1 < codes.length) && (codes[column + 1] == WIDE_TAIL)) {
            set(column, BLANK, fill, 0);
            set(column + 1, BLANK, fill, 0);
        }
    }

    /**
     * Makes columns {@code from} to {@code to} (exclusive) blank in {@code fill}.
     */
    void erase(int from, int to, long fill) {
        var start = Math.max(0, from);
        var end = Math.min(to, codes.length);
        if (start >= end) {
            return;
        }
        splitWide(start, fill);
        splitWide(end - 1, fill);
        for (var column = start; column < end; column++) {
            set(column, BLANK, fill, 0);
        }
    }

    /**
     * Inserts {@code count} blank cells at {@code column}, moving the cells from there right; those pushed past
     * {@code limit} (exclusive) are lost.
     */
    void insert(int column, int count, int limit, long fill) {
        var end = Math.min(limit, codes.length);
        if ((column < 0) || (column >= end)) {
            return;
        }
        splitWide(column, fill);
        var n = Math.min(count, end - column);
        for (var at = end - 1; at >= column + n; at--) {
            move(at - n, at);
        }
        for (var at = column; at < column + n; at++) {
            set(at, BLANK, fill, 0);
        }
        if (isWideHeadCut(end - 1)) {
            set(end - 1, BLANK, fill, 0);
        }
    }

    /**
     * Deletes {@code count} cells at {@code column}, moving the cells after them left up to {@code limit} (exclusive)
     * and filling the end with blanks.
     */
    void delete(int column, int count, int limit, long fill) {
        var end = Math.min(limit, codes.length);
        if ((column < 0) || (column >= end)) {
            return;
        }
        splitWide(column, fill);
        var n = Math.min(count, end - column);
        splitWide(column + n - 1, fill);
        for (var at = column; at < end - n; at++) {
            move(at + n, at);
        }
        for (var at = end - n; at < end; at++) {
            set(at, BLANK, fill, 0);
        }
        if (codes[column] == WIDE_TAIL) {
            set(column, BLANK, fill, 0);
        }
    }

    /**
     * Whether {@code column} holds the first half of a wide character whose second half is not after it.
     */
    private boolean isWideHeadCut(int column) {
        var code = codes[column];
        if ((code == BLANK) || (code == WIDE_TAIL) || (CharWidth.of(code) != 2)) {
            return false;
        }
        return (column + 1 >= codes.length) || (codes[column + 1] != WIDE_TAIL);
    }

    private void move(int from, int to) {
        codes[to] = codes[from];
        styles[to] = styles[from];
        if (links != null) {
            links[to] = links[from];
        }
        if (clusters != null) {
            var cluster = clusters.remove(from);
            clusters.remove(to);
            if (cluster != null) {
                clusters.put(to, cluster);
            }
        }
    }

    /**
     * Makes the line {@code columns} wide, cutting cells off its end or adding blank ones in {@code fill}.
     */
    void resize(int columns, long fill) {
        var old = codes.length;
        if (columns == old) {
            return;
        }
        codes = Arrays.copyOf(codes, columns);
        styles = Arrays.copyOf(styles, columns);
        if (links != null) {
            links = Arrays.copyOf(links, columns);
        }
        if (columns > old) {
            Arrays.fill(styles, old, columns, fill);
            return;
        }
        if (clusters != null) {
            clusters.keySet().removeIf(column -> column >= columns);
        }
        if (isWideHeadCut(columns - 1)) {
            set(columns - 1, BLANK, fill, 0);
        }
        wrapped = false;
    }
}
