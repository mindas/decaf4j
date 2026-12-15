package decaf4j.diff;

import java.util.Arrays;

/**
 * Maps line positions in one text to the matching positions in another, for scrolling two panes together. It is built
 * from matching points (line {@code from[i]} of the first text matches line {@code to[i]} of the second) and
 * interpolates between them: one to one across unchanged lines, proportionally across changed ones.
 */
public value class LineMap {

    private final int[] from;
    private final int[] to;

    /**
     * Takes matching points in increasing order. The first should be (0, 0) and the last the two line counts.
     */
    public LineMap(int[] from, int[] to) {
        this.from = from;
        this.to = to;
    }

    /**
     * Builds the map of a diff's hunks, from the first text's lines to the second's.
     */
    public static LineMap of(Iterable<Hunk> hunks, int fromLines, int toLines) {
        var from = new int[16];
        var to = new int[16];
        var count = 0;
        for (var hunk : hunks) {
            if (count + 2 > from.length) {
                from = Arrays.copyOf(from, from.length * 2);
                to = Arrays.copyOf(to, to.length * 2);
            }
            from[count] = hunk.fromStart();
            to[count] = hunk.toStart();
            from[count + 1] = hunk.fromEnd();
            to[count + 1] = hunk.toEnd();
            count += 2;
        }
        var allFrom = new int[count + 2];
        var allTo = new int[count + 2];
        System.arraycopy(from, 0, allFrom, 1, count);
        System.arraycopy(to, 0, allTo, 1, count);
        allFrom[count + 1] = fromLines;
        allTo[count + 1] = toLines;
        return new LineMap(allFrom, allTo);
    }

    /**
     * The position in the second text matching a (fractional) line position in the first.
     */
    public double map(double line) {
        return interpolate(from, to, line);
    }

    /**
     * The position in the first text matching a (fractional) line position in the second.
     */
    public double unmap(double line) {
        return interpolate(to, from, line);
    }

    private static double interpolate(int[] source, int[] target, double line) {
        var last = source.length - 1;
        if (line <= source[0]) {
            return target[0] + (line - source[0]);
        }
        if (line >= source[last]) {
            return target[last] + (line - source[last]);
        }
        // The last point at or before the line; equal points (a block missing on this side) are skipped past.
        var low = 0;
        var high = last;
        while (high - low > 1) {
            var mid = (low + high) >>> 1;
            if (source[mid] <= line) {
                low = mid;
            } else {
                high = mid;
            }
        }
        var span = source[high] - source[low];
        if (span == 0) {
            return target[high];
        }
        return target[low] + ((line - source[low]) * (target[high] - target[low]) / span);
    }
}
