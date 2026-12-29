package decaf4j.flight;

import decaf4j.profile.StackLine;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Something in a recording that may be slowing the program, in words.
 *
 * @param what    what was found
 * @param detail  how much it is
 * @param place   where in the program, or null
 * @param stack   the stack that counts for the most of it; empty when it is about no place
 */
public value record Finding(Kind kind, String what, String detail, StackLine place, List<StackLine> stack) {

    public enum Kind {
        CPU("CPU"),
        WAITING("Waiting"),
        MEMORY("Memory"),
        ERRORS("Exceptions"),
        RECORDING("Recording");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * How many places of a kind are told of.
     */
    private static final int PLACES = 3;

    /**
     * The least share of the CPU samples, and of the time that passed, a place is told of for.
     */
    private static final double SHARE = 0.05;

    private static final double BUSY = 0.8;

    private static final double PAUSED = 0.02;

    private static final double LONG_PAUSE_MILLIS = 200;

    private static final double THROWN_A_SECOND = 100;

    /**
     * What a recording, or the part of one, shows; {@code ours} tells the user's own classes.
     */
    public static List<Finding> of(FlightRecording recording, Predicate<String> ours) {
        var findings = new ArrayList<Finding>();
        cpu(recording, ours, findings);
        waiting(recording, ours, findings);
        memory(recording, ours, findings);
        thrown(recording, findings);
        if (recording.lostData()) {
            findings.add(about(Kind.RECORDING, "Some of what happened was not recorded", "The JVM had more to write than it could"));
        }
        return findings;
    }

    private static Finding about(Kind kind, String what, String detail) {
        return new Finding(kind, what, detail, null, List.of());
    }

    private static void cpu(FlightRecording recording, Predicate<String> ours, List<Finding> findings) {
        var loads = recording.loads();
        if (!loads.isEmpty()) {
            var program = loads.stream()
                .mapToDouble(FlightRecording.Load::program)
                .average()
                .orElse(0);
            var machine = loads.stream()
                .mapToDouble(FlightRecording.Load::machine)
                .average()
                .orElse(0);
            var detail = percent(program) + " of the machine's processors for this program, " + percent(machine) + " for all that ran";
            var what = (machine < BUSY) ? "The processors had room to spare" : "The processors were nearly always busy";
            findings.add(about(Kind.CPU, what, detail));
        }
        var all = recording.samples().size();
        Hotspots.of(recording.samples(), _ -> "", ours).stream()
            .filter(spot -> spot.weight() >= SHARE * all)
            .limit(PLACES)
            .map(spot -> new Finding(
                Kind.CPU,
                "Runs in " + name(spot.place()),
                percent((double) spot.weight() / all) + " of the CPU the program's Java code used",
                spot.place(),
                spot.stack()
            ))
            .forEach(findings::add);
    }

    private static void waiting(FlightRecording recording, Predicate<String> ours, List<Finding> findings) {
        var held = recording.waits().stream()
            .filter(wait -> !wait.idle() && (wait.kind() != WaitKind.SLEEP))
            .toList();
        Hotspots.of(held, wait -> wait.kind().label(), ours).stream()
            .filter(spot -> spot.weight() >= SHARE * recording.span().millis())
            .limit(PLACES)
            .map(spot -> new Finding(
                Kind.WAITING,
                spot.what() + ": waits in " + name(spot.place()),
                seconds(spot.weight()) + " in all, in " + spot.count() + (spot.count() == 1 ? " wait" : " waits") + ", the longest " +
                    seconds(spot.longest()),
                spot.place(),
                spot.stack()
            ))
            .forEach(findings::add);
    }

    private static void memory(FlightRecording recording, Predicate<String> ours, List<Finding> findings) {
        var paused = recording.collections().stream().mapToDouble(FlightRecording.Collection::pauseMillis).sum();
        var longest = recording.collections().stream()
            .mapToDouble(FlightRecording.Collection::longestMillis)
            .max()
            .orElse(0);
        var share = paused / Math.max(1, recording.span().millis());
        if (!recording.collections().isEmpty()) {
            var much = (share >= PAUSED) || (longest >= LONG_PAUSE_MILLIS);
            findings.add(about(
                Kind.MEMORY,
                much ? "Garbage collection held the program up" : "Garbage collection hardly held the program up",
                String.format(
                    Locale.ROOT,
                    "%.1f %% of the time, in %d collections; the longest pause was %.0f ms",
                    100 * share,
                    recording.collections().size(),
                    longest
                )
            ));
        }
        var all = recording.allocations().stream().mapToLong(FlightRecording.Allocation::bytes).sum();
        Hotspots.of(recording.allocations(), FlightRecording.Allocation::type, ours).stream()
            .filter(spot -> spot.weight() >= SHARE * all)
            .limit(PLACES)
            .map(spot -> new Finding(
                Kind.MEMORY,
                "Allocates " + spot.what() + " in " + name(spot.place()),
                percent((double) spot.weight() / all) + " of the memory allocated",
                spot.place(),
                spot.stack()
            ))
            .forEach(findings::add);
    }

    private static void thrown(FlightRecording recording, List<Finding> findings) {
        if (recording.thrown().size() < 2) {
            return;
        }
        var count = recording.thrown().getLast().count() - recording.thrown().getFirst().count();
        var millis = recording.thrown().getLast().time() - recording.thrown().getFirst().time();
        var rate = 1000.0 * count / Math.max(1, millis);
        if (rate >= THROWN_A_SECOND) {
            findings.add(about(Kind.ERRORS, "Many exceptions are thrown", String.format(Locale.ROOT, "%.0f a second", rate)));
        }
    }

    private static String name(StackLine line) {
        if (line == null) {
            return "a place that is not known";
        }
        var name = line.className().substring(line.className().lastIndexOf('.') + 1) + "." + line.method();
        return (line.line() > 0) ? name + ", line " + line.line() : name;
    }

    private static String percent(double share) {
        return String.format(Locale.ROOT, "%.0f %%", 100 * share);
    }

    private static String seconds(long millis) {
        return (millis < 1000) ? millis + " ms" : String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
    }
}
