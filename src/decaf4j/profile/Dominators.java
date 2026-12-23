package decaf4j.profile;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Finds what keeps each object in memory: its immediate dominator, the last object that every way to it from the
 * garbage collector's roots goes through. Lengauer and Tarjan's algorithm, with path compression.
 *
 * <p>The objects reached are numbered from 2 in the order a depth-first walk comes to them; 1 stands for the roots all
 * together. The algorithm works on those numbers.
 *
 * <p>Identity class: it is the state of one calculation, whose tables are given back by {@link #close}.
 */
final class Dominators implements AutoCloseable {

    private final LongTable outStarts;
    private final IntTable outs;
    private final LongTable inStarts;
    private final IntTable ins;
    private final BitSet roots = new BitSet();
    private final IntTable numbers;
    private final IntTable objects;
    private final IntTable parents;
    private final LongTable cursors;
    private int count = 1;

    /**
     * @param outStarts  where each object's references start in {@code outs}, with one more for the end
     * @param inStarts   the same for the objects that refer to each
     */
    Dominators(LongTable outStarts, IntTable outs, LongTable inStarts, IntTable ins) {
        this.outStarts = outStarts;
        this.outs = outs;
        this.inStarts = inStarts;
        this.ins = ins;
        var size = outStarts.size() - 1;
        numbers = IntTable.zeros(size);
        objects = IntTable.zeros(size + 2);
        parents = IntTable.zeros(size + 2);
        cursors = LongTable.zeros(size + 2);
    }

    /**
     * Walks from {@code object}, a root, to all it reaches that wasn't reached before.
     */
    void addRoot(int object) {
        roots.set(object);
        if (numbers.get(object) != 0) {
            return;
        }
        visit(object, 1);
        var at = count;
        while (at != 1) {
            var from = objects.get(at);
            var cursor = cursors.get(at);
            if (cursor == outStarts.get(from + 1L)) {
                at = parents.get(at);
                continue;
            }
            cursors.set(at, cursor + 1);
            var to = outs.get(cursor);
            if (numbers.get(to) == 0) {
                visit(to, at);
                at = count;
            }
        }
    }

    private void visit(int object, int parent) {
        count++;
        numbers.set(object, count);
        objects.set(count, object);
        parents.set(count, parent);
        cursors.set(count, outStarts.get(object));
    }

    boolean isReached(int object) {
        return numbers.get(object) != 0;
    }

    /**
     * The highest number given; the objects have 2 to this.
     */
    int count() {
        return count;
    }

    int object(int number) {
        return objects.get(number);
    }

    /**
     * The number of each numbered object's immediate dominator, always lower than its own.
     */
    IntTable find() {
        cursors.close();
        var size = count + 1L;
        var dominators = IntTable.zeros(size);
        try (var semi = IntTable.zeros(size);
             var label = IntTable.zeros(size);
             var ancestor = IntTable.zeros(size);
             var bucket = IntTable.zeros(size);
             var nextInBucket = IntTable.zeros(size)) {
            for (var i = 1; i <= count; i++) {
                semi.set(i, i);
                label.set(i, i);
            }
            var stack = new int[1024];
            for (var w = count; w >= 2; w--) {
                var object = objects.get(w);
                var best = roots.get(object) ? 1 : w;
                for (var edge = inStarts.get(object); edge < inStarts.get(object + 1L); edge++) {
                    var v = numbers.get(ins.get(edge));
                    if (v != 0) {
                        stack = compress(v, ancestor, label, semi, stack);
                        best = Math.min(best, semi.get(label.get(v)));
                    }
                }
                semi.set(w, best);
                nextInBucket.set(w, bucket.get(best));
                bucket.set(best, w);
                var parent = parents.get(w);
                ancestor.set(w, parent);
                for (var v = bucket.get(parent); v != 0; v = nextInBucket.get(v)) {
                    stack = compress(v, ancestor, label, semi, stack);
                    var u = label.get(v);
                    dominators.set(v, (semi.get(u) < semi.get(v)) ? u : parent);
                }
                bucket.set(parent, 0);
            }
            for (var w = 2; w <= count; w++) {
                if (dominators.get(w) != semi.get(w)) {
                    dominators.set(w, dominators.get(dominators.get(w)));
                }
            }
            return dominators;
        } catch (RuntimeException | Error e) {
            dominators.close();
            throw e;
        }
    }

    /**
     * Makes {@code v}'s label the one with the lowest semidominator on the way to its tree's root, and that way short.
     * The way is kept in {@code stack}, as it may be millions long; returns it, or the longer one it needed.
     */
    private static int[] compress(int v, IntTable ancestor, IntTable label, IntTable semi, int[] stack) {
        var depth = 0;
        var way = stack;
        for (var at = v; (ancestor.get(at) != 0) && (ancestor.get(ancestor.get(at)) != 0); at = ancestor.get(at)) {
            if (depth == way.length) {
                way = Arrays.copyOf(way, depth * 2);
            }
            way[depth++] = at;
        }
        while (depth > 0) {
            var at = way[--depth];
            var above = ancestor.get(at);
            if (semi.get(label.get(above)) < semi.get(label.get(at))) {
                label.set(at, label.get(above));
            }
            ancestor.set(at, ancestor.get(above));
        }
        return way;
    }

    @Override
    public void close() {
        numbers.close();
        objects.close();
        parents.close();
        cursors.close();
    }
}
