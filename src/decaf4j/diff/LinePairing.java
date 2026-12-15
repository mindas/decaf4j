package decaf4j.diff;

import java.util.ArrayList;
import java.util.List;

/**
 * Decides which old line became which new line inside a changed block, so that changes within a line can be shown. Lines
 * are paired in order, choosing the pairs that are most alike in total; a line with no similar partner stays unpaired.
 * Large blocks, where trying every pairing would be slow, are paired top to bottom instead.
 */
final class LinePairing {

    /**
     * An old line, a new line, and the changes between them.
     */
    value record Pair(int left, int right, InlineDiff.Result changes) {
    }

    private static final double MIN_SIMILARITY = 0.45;
    private static final int MAX_CELLS = 2500;

    private LinePairing() {
    }

    static List<Pair> pair(List<String> left, List<String> right, Hunk hunk, WhitespaceMode mode) {
        var leftStart = hunk.fromStart();
        var rightStart = hunk.toStart();
        var rows = hunk.fromLength();
        var columns = hunk.toLength();
        var pairs = new ArrayList<Pair>();
        if ((rows == 0) || (columns == 0)) {
            return pairs;
        }
        if ((long) rows * columns > MAX_CELLS) {
            for (var i = 0; i < Math.min(rows, columns); i++) {
                var changes = InlineDiff.compare(left.get(leftStart + i), right.get(rightStart + i), mode);
                if (changes.similarity() >= MIN_SIMILARITY) {
                    pairs.add(new Pair(leftStart + i, rightStart + i, changes));
                }
            }
            return pairs;
        }
        var changes = new InlineDiff.Result[rows][columns];
        // best[i][j]: the highest total similarity pairing the first i old lines with the first j new lines.
        var best = new double[rows + 1][columns + 1];
        for (var i = 1; i <= rows; i++) {
            for (var j = 1; j <= columns; j++) {
                var result = InlineDiff.compare(left.get(leftStart + i - 1), right.get(rightStart + j - 1), mode);
                changes[i - 1][j - 1] = result;
                var score = Math.max(best[i - 1][j], best[i][j - 1]);
                if (result.similarity() >= MIN_SIMILARITY) {
                    score = Math.max(score, best[i - 1][j - 1] + result.similarity());
                }
                best[i][j] = score;
            }
        }
        var i = rows;
        var j = columns;
        while ((i > 0) && (j > 0)) {
            if (best[i][j] == best[i - 1][j]) {
                i--;
            } else if (best[i][j] == best[i][j - 1]) {
                j--;
            } else {
                pairs.add(new Pair(leftStart + i - 1, rightStart + j - 1, changes[i - 1][j - 1]));
                i--;
                j--;
            }
        }
        return pairs.reversed();
    }
}
