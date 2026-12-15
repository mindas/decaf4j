package decaf4j.diff;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The differences between two texts, line by line, with the changed characters of lines that were edited rather than
 * replaced.
 */
public final class TwoWayDiff {

    private final List<Hunk> hunks;
    private final int[] hunkOfLeftLine;
    private final int[] hunkOfRightLine;
    private final Map<Integer, int[]> leftSpans = new HashMap<>();
    private final Map<Integer, int[]> rightSpans = new HashMap<>();
    private final LineMap lineMap;

    private TwoWayDiff(List<String> left, List<String> right, List<Hunk> hunks, WhitespaceMode mode) {
        this.hunks = hunks;
        hunkOfLeftLine = new int[left.size()];
        hunkOfRightLine = new int[right.size()];
        Arrays.fill(hunkOfLeftLine, -1);
        Arrays.fill(hunkOfRightLine, -1);
        for (var index = 0; index < hunks.size(); index++) {
            var hunk = hunks.get(index);
            for (var line = hunk.fromStart(); line < hunk.fromEnd(); line++) {
                hunkOfLeftLine[line] = index;
            }
            for (var line = hunk.toStart(); line < hunk.toEnd(); line++) {
                hunkOfRightLine[line] = index;
            }
            for (var pair : LinePairing.pair(left, right, hunk, mode)) {
                leftSpans.put(pair.left(), pair.changes().left());
                rightSpans.put(pair.right(), pair.changes().right());
            }
        }
        lineMap = LineMap.of(hunks, left.size(), right.size());
    }

    public static TwoWayDiff compare(List<String> left, List<String> right, WhitespaceMode mode) {
        var ids = new LineIds(mode);
        var hunks = EditScript.compute(ids.of(left), ids.of(right), ids.blank());
        return new TwoWayDiff(left, right, hunks, mode);
    }

    public List<Hunk> hunks() {
        return hunks;
    }

    /**
     * The index of the hunk a left line belongs to, or -1 when the line is unchanged.
     */
    public int hunkOfLeftLine(int line) {
        return ((line >= 0) && (line < hunkOfLeftLine.length)) ? hunkOfLeftLine[line] : -1;
    }

    public int hunkOfRightLine(int line) {
        return ((line >= 0) && (line < hunkOfRightLine.length)) ? hunkOfRightLine[line] : -1;
    }

    /**
     * The changed character ranges of a left line, or null when the whole line changed or none of it did.
     */
    public int[] leftSpans(int line) {
        return leftSpans.get(line);
    }

    public int[] rightSpans(int line) {
        return rightSpans.get(line);
    }

    public LineMap lineMap() {
        return lineMap;
    }
}
