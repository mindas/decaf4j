package decaf4j.flight;

import decaf4j.profile.StackLine;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Adds up what was recorded by the place in the program it belongs to.
 */
public final class Hotspots {

    /**
     * A place, and what it counts for.
     *
     * @param what     what it is about, by {@code by}: a kind of wait, a class of objects; blank for CPU
     * @param place    the line it counts for; null when nothing is known of where it was
     * @param weight   what it counts for by itself, and {@code total} with all that its method called
     * @param longest  the most one of it counted for
     * @param stack    the stack that counted for the most
     */
    public value record Spot(String what, StackLine place, long weight, long total, int count, long longest, List<StackLine> stack) {
    }

    private value record Key(String what, String className, String method, int line) {
    }

    private value record MethodKey(String className, String method) {
    }

    /**
     * Identity class: it adds up.
     */
    private static final class Sum {

        private final String what;
        private final StackLine place;
        private final Map<List<StackLine>, Long> stacks = new HashMap<>();
        private long weight;
        private long longest;
        private int count;

        private Sum(String what, StackLine place) {
            this.what = what;
            this.place = place;
        }
    }

    private Hotspots() {
    }

    /**
     * The line of a stack that something counts for: the first of the user's own code, as what it called of the JDK and of
     * libraries it is there for; the very first when none is, or {@code ours} is null.
     */
    public static StackLine placeOf(List<StackLine> stack, Predicate<String> ours) {
        if (stack.isEmpty()) {
            return null;
        }
        if (ours != null) {
            for (var line : stack) {
                // A lambda's own class has no source: what it runs is a method of the class it is in.
                if (!line.className().endsWith("$$Lambda") && ours.test(line.className())) {
                    return line;
                }
            }
        }
        return stack.getFirst();
    }

    /**
     * The places, those that count for the most first, each with what it is about by {@code what}.
     */
    public static <T extends Weighted> List<Spot> of(Collection<T> all, Function<T, String> what, Predicate<String> ours) {
        var sums = new HashMap<Key, Sum>();
        var totals = new HashMap<MethodKey, Long>();
        for (var each : all) {
            var place = placeOf(each.stack(), ours);
            var about = what.apply(each);
            var key = (place == null) ? new Key(about, "", "", 0) : new Key(about, place.className(), place.method(), place.line());
            var sum = sums.computeIfAbsent(key, _ -> new Sum(about, place));
            sum.weight += each.weight();
            sum.longest = Math.max(sum.longest, each.weight());
            sum.count++;
            sum.stacks.merge(each.stack(), each.weight(), Long::sum);
            // A method that calls itself counts once.
            var methods = new HashSet<MethodKey>();
            for (var line : each.stack()) {
                methods.add(new MethodKey(line.className(), line.method()));
            }
            methods.forEach(method -> totals.merge(method, each.weight(), Long::sum));
        }
        return sums.values().stream()
            .map(sum -> spot(sum, totals))
            .sorted(Comparator.comparingLong(Spot::weight).reversed())
            .toList();
    }

    private static Spot spot(Sum sum, Map<MethodKey, Long> totals) {
        var stack = sum.stacks.entrySet().stream()
            .max(Map.Entry.comparingByValue())
            .map(Map.Entry::getKey)
            .orElse(List.of());
        var total = (sum.place == null)
            ? sum.weight
            : totals.getOrDefault(new MethodKey(sum.place.className(), sum.place.method()), sum.weight);
        return new Spot(sum.what, sum.place, sum.weight, total, sum.count, sum.longest, stack);
    }

    /**
     * Whether a class is of the JDK, by its name.
     */
    public static boolean isJdk(String className) {
        for (var start : new String[] {"java.", "javax.", "jdk.", "sun.", "com.sun."}) {
            if (className.startsWith(start)) {
                return true;
            }
        }
        return className.isEmpty();
    }
}
