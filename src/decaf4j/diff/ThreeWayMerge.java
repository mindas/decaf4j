package decaf4j.diff;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Splits a three-way merge into chunks. Each side is compared with the base; base lines that both sides kept are fixed
 * points where all three texts are in step. Runs of such lines become unchanged chunks, and what lies between two runs
 * is a chunk changed by one side, by both in the same way, or by both differently (a conflict).
 *
 * <p>A conflict keeps each side's lines whole, even lines both sides share at its start or end. Splitting those off
 * would break taking both sides: two added methods that end in the same {@code }} would share one closing brace.
 */
public final class ThreeWayMerge {

    private final int[] base;
    private final int[] ours;
    private final int[] theirs;
    private final List<MergeChunk> chunks = new ArrayList<>();

    private ThreeWayMerge(int[] base, int[] ours, int[] theirs) {
        this.base = base;
        this.ours = ours;
        this.theirs = theirs;
    }

    public static List<MergeChunk> compute(List<String> base, List<String> ours, List<String> theirs, WhitespaceMode mode) {
        var ids = new LineIds(mode);
        var merge = new ThreeWayMerge(ids.of(base), ids.of(ours), ids.of(theirs));
        merge.run(ids.blank());
        return merge.chunks;
    }

    private void run(int blank) {
        var keptInOurs = keptLines(EditScript.compute(base, ours, blank), base.length);
        var keptInTheirs = keptLines(EditScript.compute(base, theirs, blank), base.length);
        var b = 0;
        var o = 0;
        var t = 0;
        while ((b < base.length) || (o < ours.length) || (t < theirs.length)) {
            var run = 0;
            while ((b + run < base.length) && (keptInOurs[b + run] == o + run) && (keptInTheirs[b + run] == t + run)) {
                run++;
            }
            if (run > 0) {
                chunks.add(new MergeChunk(MergeChunk.Kind.UNCHANGED, b, b + run, o, o + run, t, t + run));
                b += run;
                o += run;
                t += run;
                continue;
            }
            var next = b;
            while ((next < base.length) && ((keptInOurs[next] < 0) || (keptInTheirs[next] < 0))) {
                next++;
            }
            var oursEnd = (next < base.length) ? keptInOurs[next] : ours.length;
            var theirsEnd = (next < base.length) ? keptInTheirs[next] : theirs.length;
            var kind = kindOf(b, next, o, oursEnd, t, theirsEnd);
            chunks.add(new MergeChunk(kind, b, next, o, oursEnd, t, theirsEnd));
            b = next;
            o = oursEnd;
            t = theirsEnd;
        }
    }

    /**
     * For each base line, the line of the other text it was kept as, or -1 if it was changed.
     */
    private static int[] keptLines(List<Hunk> hunks, int baseLength) {
        var kept = new int[baseLength];
        Arrays.fill(kept, -1);
        var from = 0;
        var to = 0;
        for (var hunk : hunks) {
            while (from < hunk.fromStart()) {
                kept[from++] = to++;
            }
            from = hunk.fromEnd();
            to = hunk.toEnd();
        }
        while (from < baseLength) {
            kept[from++] = to++;
        }
        return kept;
    }

    private MergeChunk.Kind kindOf(int baseStart, int baseEnd, int oursStart, int oursEnd, int theirsStart, int theirsEnd) {
        var oursSame = sameLines(base, baseStart, baseEnd, ours, oursStart, oursEnd);
        var theirsSame = sameLines(base, baseStart, baseEnd, theirs, theirsStart, theirsEnd);
        if (oursSame && theirsSame) {
            return MergeChunk.Kind.UNCHANGED;
        }
        if (oursSame) {
            return MergeChunk.Kind.THEIRS;
        }
        if (theirsSame) {
            return MergeChunk.Kind.OURS;
        }
        if (sameLines(ours, oursStart, oursEnd, theirs, theirsStart, theirsEnd)) {
            return MergeChunk.Kind.BOTH;
        }
        return MergeChunk.Kind.CONFLICT;
    }

    private static boolean sameLines(int[] a, int aStart, int aEnd, int[] b, int bStart, int bEnd) {
        return Arrays.equals(a, aStart, aEnd, b, bStart, bEnd);
    }
}
