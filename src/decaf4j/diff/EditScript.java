package decaf4j.diff;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds the places where two sequences of ints differ, with as few insertions and deletions as possible.
 *
 * <p>This is Eugene Myers' O(ND) algorithm ("An O(ND) Difference Algorithm and Its Variations", 1986) in its linear-space
 * form. Paths through the edit graph are grown from the start and from the end at the same time, one edit per round,
 * until they meet; the stretch of matches where they meet lies on a shortest path, so the problem splits there into two
 * smaller ones that are solved the same way. Matching items at the ends of a range are trimmed before searching.
 *
 * <p>When the inputs are so different that an exact answer would take long, the search stops after a fixed number of
 * rounds and splits at the furthest point the forward search reached. The result is still a correct edit script, only
 * perhaps not the shortest.
 *
 * <p>Afterwards, each pure insertion or deletion is slid to the position that reads best (see {@link #slide}).
 */
public final class EditScript {

    private static final int MIN_ROUND_LIMIT = 1024;

    private final int[] a;
    private final int[] b;
    private final boolean[] deleted;
    private final boolean[] inserted;
    private final int roundLimit;

    private EditScript(int[] a, int[] b) {
        this.a = a;
        this.b = b;
        deleted = new boolean[a.length];
        inserted = new boolean[b.length];
        roundLimit = Math.max(MIN_ROUND_LIMIT, 4 * (int) Math.sqrt(a.length + b.length));
    }

    /**
     * Returns the hunks that turn {@code a} into {@code b}, in order. {@code blank} is the value of a blank line, which
     * a slid hunk prefers to end with; pass a value that does not occur when that does not apply.
     */
    public static List<Hunk> compute(int[] a, int[] b, int blank) {
        var script = new EditScript(a, b);
        script.solve(0, a.length, 0, b.length);
        return slide(script.hunks(), a, b, blank);
    }

    /**
     * Marks the items of {@code a[aFrom, aTo)} and {@code b[bFrom, bTo)} that are not in a longest common subsequence.
     */
    private void solve(int aFrom, int aTo, int bFrom, int bTo) {
        while ((aFrom < aTo) && (bFrom < bTo) && (a[aFrom] == b[bFrom])) {
            aFrom++;
            bFrom++;
        }
        while ((aFrom < aTo) && (bFrom < bTo) && (a[aTo - 1] == b[bTo - 1])) {
            aTo--;
            bTo--;
        }
        if (aFrom == aTo) {
            Arrays.fill(inserted, bFrom, bTo, true);
            return;
        }
        if (bFrom == bTo) {
            Arrays.fill(deleted, aFrom, aTo, true);
            return;
        }
        var split = meetingPoint(aFrom, aTo, bFrom, bTo);
        if (split == null) {
            Arrays.fill(deleted, aFrom, aTo, true);
            Arrays.fill(inserted, bFrom, bTo, true);
            return;
        }
        solve(aFrom, aFrom + split[0], bFrom, bFrom + split[1]);
        solve(aFrom + split[0], aTo, bFrom + split[1], bTo);
    }

    /**
     * Grows paths from both corners of the edit graph of the two ranges until they overlap, and returns the point where
     * they did, relative to the ranges' starts, as {@code {x, y}}. The point is strictly inside the graph, so both
     * halves are smaller problems. Returns null when the ranges have nothing in common.
     *
     * <p>{@code reach[k]} holds the furthest x reached on diagonal {@code k = x - y}. For the backward search,
     * coordinates are measured from the far corner, so its diagonal {@code k} is the forward diagonal
     * {@code delta - k}.
     */
    private int[] meetingPoint(int aFrom, int aTo, int bFrom, int bTo) {
        var n = aTo - aFrom;
        var m = bTo - bFrom;
        var delta = n - m;
        var deltaOdd = (delta & 1) != 0;
        var rounds = (n + m + 1) / 2;
        var middle = rounds + 1;
        var forward = new int[(2 * rounds) + 3];
        var backward = new int[forward.length];
        Arrays.fill(forward, -1);
        Arrays.fill(backward, -1);
        forward[middle + 1] = 0;
        backward[middle + 1] = 0;
        // Diagonals that have run off the graph are dropped from later rounds by narrowing these bounds.
        var forwardLow = 0;
        var forwardHigh = 0;
        var backwardLow = 0;
        var backwardHigh = 0;
        for (var d = 0; d <= rounds; d++) {
            for (var k = -d + forwardLow; k <= d - forwardHigh; k += 2) {
                var x = furthestStart(forward, middle, k, d);
                var y = x - k;
                while ((x < n) && (y < m) && (a[aFrom + x] == b[bFrom + y])) {
                    x++;
                    y++;
                }
                forward[middle + k] = x;
                if (x > n) {
                    forwardHigh += 2;
                } else if (y > m) {
                    forwardLow += 2;
                } else if (deltaOdd) {
                    var other = middle + delta - k;
                    var overlaps = (other >= 0) &&
                        (other < backward.length) &&
                        (backward[other] >= 0) &&
                        (x >= n - backward[other]);
                    if (overlaps && isInside(x, y, n, m)) {
                        return new int[] {x, y};
                    }
                }
            }
            for (var k = -d + backwardLow; k <= d - backwardHigh; k += 2) {
                var x = furthestStart(backward, middle, k, d);
                var y = x - k;
                while ((x < n) && (y < m) && (a[aTo - 1 - x] == b[bTo - 1 - y])) {
                    x++;
                    y++;
                }
                backward[middle + k] = x;
                if (x > n) {
                    backwardHigh += 2;
                } else if (y > m) {
                    backwardLow += 2;
                } else if (!deltaOdd) {
                    var other = middle + delta - k;
                    if ((other >= 0) && (other < forward.length) && (forward[other] >= 0)) {
                        var forwardX = forward[other];
                        var forwardY = forwardX - (other - middle);
                        if ((forwardX >= n - x) && isInside(forwardX, forwardY, n, m)) {
                            return new int[] {forwardX, forwardY};
                        }
                    }
                }
            }
            if (d >= roundLimit) {
                return furthestForwardPoint(forward, middle, d - forwardHigh, -d + forwardLow, n, m);
            }
        }
        return null;
    }

    /**
     * Where a path on diagonal {@code k} starts in round {@code d}: one step down from diagonal {@code k + 1}, or one
     * step right from diagonal {@code k - 1}, whichever reaches further.
     */
    private static int furthestStart(int[] reach, int middle, int k, int d) {
        var fromAbove = (k == -d) || ((k != d) && (reach[middle + k - 1] < reach[middle + k + 1]));
        return fromAbove ? reach[middle + k + 1] : reach[middle + k - 1] + 1;
    }

    private static boolean isInside(int x, int y, int n, int m) {
        return (x >= 0) && (y >= 0) && (x <= n) && (y <= m) && ((x + y) > 0) && ((x + y) < (n + m));
    }

    /**
     * The point the forward search got furthest with, for giving up on an exact answer; null if there is none inside.
     */
    private static int[] furthestForwardPoint(int[] forward, int middle, int high, int low, int n, int m) {
        int[] best = null;
        for (var k = low; k <= high; k++) {
            var x = forward[middle + k];
            var y = x - k;
            if ((x >= 0) && isInside(x, y, n, m) && ((best == null) || ((x + y) > (best[0] + best[1])))) {
                best = new int[] {x, y};
            }
        }
        return best;
    }

    private List<Hunk> hunks() {
        var hunks = new ArrayList<Hunk>();
        var i = 0;
        var j = 0;
        while ((i < a.length) || (j < b.length)) {
            if ((i < a.length) && (j < b.length) && !deleted[i] && !inserted[j]) {
                i++;
                j++;
                continue;
            }
            var fromStart = i;
            var toStart = j;
            while ((i < a.length) && deleted[i]) {
                i++;
            }
            while ((j < b.length) && inserted[j]) {
                j++;
            }
            if ((i == fromStart) && (j == toStart)) {
                throw new IllegalStateException("edit script out of step at " + i + ", " + j);
            }
            hunks.add(new Hunk(fromStart, i, toStart, j));
        }
        return hunks;
    }

    /**
     * Moves each pure insertion or deletion to where it reads best. A run of added lines that repeats the lines around
     * it can sit in several places with the same meaning: {@code a, b, a} added after {@code b} could also be
     * {@code b, a, b} added before it. Among those places, the lowest one whose last line is blank is chosen, so that
     * an added method comes out as the method and the blank line after it; failing that, the lowest one.
     */
    static List<Hunk> slide(List<Hunk> hunks, int[] a, int[] b, int blank) {
        var result = new ArrayList<Hunk>(hunks.size());
        for (var index = 0; index < hunks.size(); index++) {
            var hunk = hunks.get(index);
            var deletion = (hunk.toLength() == 0) && (hunk.fromLength() > 0);
            var insertion = (hunk.fromLength() == 0) && (hunk.toLength() > 0);
            if (!deletion && !insertion) {
                result.add(hunk);
                continue;
            }
            var lines = deletion ? a : b;
            var start = deletion ? hunk.fromStart() : hunk.toStart();
            var end = deletion ? hunk.fromEnd() : hunk.toEnd();
            var floor = result.isEmpty() ? 0 : endOn(result.getLast(), deletion);
            var ceiling = (index + 1 < hunks.size()) ? startOn(hunks.get(index + 1), deletion) : lines.length;
            var up = 0;
            while ((start - up > floor) && (lines[start - up - 1] == lines[end - up - 1])) {
                up++;
            }
            var down = 0;
            while ((end + down < ceiling) && (lines[start + down] == lines[end + down])) {
                down++;
            }
            var shift = down;
            for (var s = down; s >= -up; s--) {
                if (lines[end + s - 1] == blank) {
                    shift = s;
                    break;
                }
            }
            if (deletion) {
                result.add(new Hunk(start + shift, end + shift, hunk.toStart() + shift, hunk.toEnd() + shift));
            } else {
                result.add(new Hunk(hunk.fromStart() + shift, hunk.fromEnd() + shift, start + shift, end + shift));
            }
        }
        return joinTouching(result);
    }

    /**
     * Joins hunks that sliding left with no unchanged line between them.
     */
    private static List<Hunk> joinTouching(List<Hunk> hunks) {
        var joined = new ArrayList<Hunk>(hunks.size());
        for (var hunk : hunks) {
            var last = joined.isEmpty() ? null : joined.getLast();
            if ((last != null) && (last.fromEnd() == hunk.fromStart()) && (last.toEnd() == hunk.toStart())) {
                joined.set(joined.size() - 1, new Hunk(last.fromStart(), hunk.fromEnd(), last.toStart(), hunk.toEnd()));
            } else {
                joined.add(hunk);
            }
        }
        return joined;
    }

    private static int endOn(Hunk hunk, boolean fromSide) {
        return fromSide ? hunk.fromEnd() : hunk.toEnd();
    }

    private static int startOn(Hunk hunk, boolean fromSide) {
        return fromSide ? hunk.fromStart() : hunk.toStart();
    }
}
