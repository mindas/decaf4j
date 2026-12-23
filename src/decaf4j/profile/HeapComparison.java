package decaf4j.profile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * How a program's heap changed from one dump to another, class by class. Objects move between dumps, so they can't be
 * told to be the same ones; what grows from dump to dump is what may leak.
 */
public final class HeapComparison {

    /**
     * A class's totals in the earlier and the later dump.
     */
    public value record Change(String name,
                               long countBefore,
                               long countAfter,
                               long shallowBefore,
                               long shallowAfter,
                               long retainedBefore,
                               long retainedAfter) {

        public long count() {
            return countAfter - countBefore;
        }

        public long shallow() {
            return shallowAfter - shallowBefore;
        }

        public long retained() {
            return retainedAfter - retainedBefore;
        }
    }

    private HeapComparison() {
    }

    /**
     * The classes whose totals differ, those whose retained size grew the most first. Classes of the same name from
     * several class loaders are taken together.
     */
    public static List<Change> compare(HeapSnapshot before, HeapSnapshot after) {
        var first = byName(before);
        var second = byName(after);
        var names = new HashSet<>(first.keySet());
        names.addAll(second.keySet());
        var changes = new ArrayList<Change>();
        for (var name : names) {
            var old = first.getOrDefault(name, new long[3]);
            var now = second.getOrDefault(name, new long[3]);
            if ((old[0] != now[0]) || (old[1] != now[1]) || (old[2] != now[2])) {
                changes.add(new Change(name, old[0], now[0], old[1], now[1], old[2], now[2]));
            }
        }
        changes.sort(Comparator.comparingLong(Change::retained).reversed());
        return List.copyOf(changes);
    }

    private static Map<String, long[]> byName(HeapSnapshot snapshot) {
        var totals = new HashMap<String, long[]>();
        for (var each : snapshot.classes()) {
            var sum = totals.computeIfAbsent(each.name(), _ -> new long[3]);
            sum[0] += each.count();
            sum[1] += each.shallow();
            sum[2] += each.retained();
        }
        return totals;
    }
}
