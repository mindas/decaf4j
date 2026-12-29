package decaf4j.flight;

import decaf4j.profile.StackLine;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stacks laid over one another from their first call on: a method, what it counts for with all it called, and the
 * methods it called. What a flame graph draws.
 *
 * <p>Identity class: a method called in two places is a node in each.
 */
public final class CallTree {

    private value record Method(String className, String name) {
    }

    private final StackLine frame;
    private final Map<Method, CallTree> byMethod = new LinkedHashMap<>();
    private List<CallTree> children = List.of();
    private long weight;

    private CallTree(StackLine frame) {
        this.frame = frame;
    }

    public static CallTree of(Collection<? extends Weighted> all) {
        var root = new CallTree(null);
        for (var each : all) {
            if (each.stack().isEmpty()) {
                continue;
            }
            var node = root;
            node.weight += each.weight();
            for (var line : each.stack().reversed()) {
                node = node.byMethod.computeIfAbsent(new Method(line.className(), line.method()), _ -> new CallTree(line));
                node.weight += each.weight();
            }
        }
        root.settle();
        return root;
    }

    /**
     * Puts the children in order, the heaviest first. A stack is at most 64 deep, so this can call itself.
     */
    private void settle() {
        var sorted = new ArrayList<>(byMethod.values());
        sorted.sort(Comparator.comparingLong(CallTree::weight).reversed());
        children = List.copyOf(sorted);
        children.forEach(CallTree::settle);
    }

    /**
     * The method, at the first of its lines that was seen; null for the whole.
     */
    public StackLine frame() {
        return frame;
    }

    public long weight() {
        return weight;
    }

    public List<CallTree> children() {
        return children;
    }

    public int depth() {
        return 1 + children.stream().mapToInt(CallTree::depth).max().orElse(0);
    }
}
