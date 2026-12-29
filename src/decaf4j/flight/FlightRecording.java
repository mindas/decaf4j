package decaf4j.flight;

import decaf4j.profile.StackLine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/**
 * What a Flight Recorder file tells of a program: where its threads ran, what they waited for, what was allocated, and
 * its CPU, memory and garbage collections over time. Read with the JDK's own reader, whatever JVM since 11 wrote it.
 */
public value record FlightRecording(Span span,
                                    List<Sample> samples,
                                    List<Wait> waits,
                                    List<Allocation> allocations,
                                    List<Load> loads,
                                    List<Heap> heaps,
                                    List<Collection> collections,
                                    List<Count> threads,
                                    List<Count> thrown,
                                    boolean lostData) {

    /**
     * The end of a stack Flight Recorder cut short, as it keeps 64 frames.
     */
    static final StackLine CUT = new StackLine("", "(deeper than was recorded)", null, 0, false);

    /**
     * A thread seen running Java code.
     */
    public value record Sample(long time, String thread, List<StackLine> stack) implements Weighted {

        @Override
        public long weight() {
            return 1;
        }
    }

    /**
     * A thread that waited.
     *
     * @param on    what for: a lock's class, or a server or file; blank when it isn't known
     * @param idle  whether it was a pool's thread with nothing to do, which holds nothing up
     */
    public value record Wait(WaitKind kind, long time, long millis, String thread, String on, boolean idle, List<StackLine> stack)
        implements Weighted {

        @Override
        public long weight() {
            return millis;
        }

        Wait within(Span span) {
            return new Wait(kind, time, span.overlap(time, millis), thread, on, idle, stack);
        }
    }

    /**
     * Memory allocated for objects of a class, which stands for {@code bytes} by the way the JVM samples.
     */
    public value record Allocation(long time, String type, long bytes, List<StackLine> stack) implements Weighted {

        @Override
        public long weight() {
            return bytes;
        }
    }

    /**
     * How busy the machine's processors were, from 0 to 1: with this program, and with all that ran.
     */
    public value record Load(long time, double program, double machine) {
    }

    public value record Heap(long time, long bytes) {
    }

    /**
     * A garbage collection, and how long the program stood still for it.
     */
    public value record Collection(long time, String name, String cause, double pauseMillis, double longestMillis) {
    }

    public value record Count(long time, long count) {
    }

    /**
     * Whether a file is a recording by its name.
     */
    public static boolean isRecording(Path file) {
        return file.getFileName().toString().toLowerCase().endsWith(".jfr");
    }

    public static FlightRecording read(Path file) throws IOException {
        if (Files.size(file) == 0) {
            throw new IOException(file.getFileName() + " is empty");
        }
        try (var events = new RecordingFile(file)) {
            var reader = new Reader();
            while (events.hasMoreEvents()) {
                reader.add(events.readEvent());
            }
            return reader.done();
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            throw new IOException(file.getFileName() + " is damaged: " + e.getMessage(), e);
        }
    }

    /**
     * Takes a file's events one by one, as one can have more than fit in memory. Equal frames and stacks are kept once.
     *
     * <p>Identity class: it gathers what it is given.
     */
    private static final class Reader {

        private final Map<StackLine, StackLine> frames = new HashMap<>();
        private final Map<List<StackLine>, List<StackLine>> stacks = new HashMap<>();
        private final List<Sample> samples = new ArrayList<>();
        private final List<Wait> waits = new ArrayList<>();
        private final List<Allocation> allocations = new ArrayList<>();
        private final List<Load> loads = new ArrayList<>();
        private final List<Heap> heaps = new ArrayList<>();
        private final List<Collection> collections = new ArrayList<>();
        private final List<Count> threads = new ArrayList<>();
        private final List<Count> thrown = new ArrayList<>();
        private final Map<String, WaitKind> kinds = new HashMap<>();
        private long first = Long.MAX_VALUE;
        private long last = Long.MIN_VALUE;
        private boolean lost;

        Reader() {
            for (var kind : WaitKind.values()) {
                kind.events().forEach(event -> kinds.put("jdk." + event, kind));
            }
        }

        void add(RecordedEvent event) {
            var time = event.getStartTime().toEpochMilli();
            var name = event.getEventType().getName();
            var kind = kinds.get(name);
            if (kind != null) {
                addWait(kind, event, time);
                return;
            }
            switch (name) {
                case "jdk.ExecutionSample" -> samples.add(new Sample(time, thread(event, "sampledThread"), stack(event)));
                case "jdk.ObjectAllocationSample" -> addAllocation(event, time, "weight");
                case "jdk.ObjectAllocationInNewTLAB" -> addAllocation(event, time, "tlabSize");
                case "jdk.ObjectAllocationOutsideTLAB" -> addAllocation(event, time, "allocationSize");
                case "jdk.CPULoad" -> loads.add(
                    new Load(time, event.getFloat("jvmUser") + event.getFloat("jvmSystem"), event.getFloat("machineTotal"))
                );
                case "jdk.GCHeapSummary" -> heaps.add(new Heap(time, event.getLong("heapUsed")));
                case "jdk.GarbageCollection" -> collections.add(new Collection(
                    time,
                    event.getString("name"),
                    event.getString("cause"),
                    millis(event.getDuration("sumOfPauses")),
                    millis(event.getDuration("longestPause"))
                ));
                case "jdk.JavaThreadStatistics" -> threads.add(new Count(time, event.getLong("activeCount")));
                case "jdk.ExceptionStatistics" -> thrown.add(new Count(time, event.getLong("throwables")));
                case "jdk.DataLoss" -> lost = true;
                default -> {
                    // Such as the settings, which are written before anything happened.
                    return;
                }
            }
            seen(time);
        }

        private void seen(long time) {
            first = Math.min(first, time);
            last = Math.max(last, time);
        }

        private void addWait(WaitKind kind, RecordedEvent event, long time) {
            var millis = event.getDuration().toMillis();
            var stack = stack(event);
            waits.add(new Wait(kind, time, millis, thread(event, "eventThread"), on(event), Idle.is(kind, stack), stack));
            seen(time + millis);
        }

        /**
         * What was waited for, by the first of the fields that tell it.
         */
        private static String on(RecordedEvent event) {
            for (var field : List.of("host", "address", "path", "monitorClass", "parkedClass")) {
                if (!event.hasField(field)) {
                    continue;
                }
                var value = event.getValue(field);
                if (value instanceof RecordedClass type) {
                    return type.getName();
                }
                if ((value instanceof String text) && !text.isBlank()) {
                    return event.hasField("port") ? text + ":" + event.getInt("port") : text;
                }
            }
            return "";
        }

        private void addAllocation(RecordedEvent event, long time, String size) {
            var type = event.getClass("objectClass");
            allocations.add(new Allocation(time, (type == null) ? "?" : readable(type.getName()), event.getLong(size), stack(event)));
        }

        /**
         * A class's name as Java has it, for an array's {@code [Ljava.lang.String;}.
         */
        private static String readable(String name) {
            var depth = name.lastIndexOf('[') + 1;
            if (depth == 0) {
                return name;
            }
            var element = name.substring(depth);
            var plain = switch (element.charAt(0)) {
                case 'B' -> "byte";
                case 'C' -> "char";
                case 'D' -> "double";
                case 'F' -> "float";
                case 'I' -> "int";
                case 'J' -> "long";
                case 'S' -> "short";
                case 'Z' -> "boolean";
                default -> element.substring(1).replace(";", "");
            };
            return plain + "[]".repeat(depth);
        }

        private static double millis(Duration duration) {
            // The longest there is stands for one not known.
            return (duration.getSeconds() == Long.MAX_VALUE) || duration.isNegative() ? 0 : duration.toNanos() / 1e6;
        }

        private static String thread(RecordedEvent event, String field) {
            if (!event.hasField(field) || !(event.getValue(field) instanceof RecordedThread thread)) {
                return "?";
            }
            var name = (thread.getJavaName() == null) ? thread.getOSName() : thread.getJavaName();
            return (name == null) || name.isEmpty() ? "thread " + thread.getId() : name;
        }

        private List<StackLine> stack(RecordedEvent event) {
            var trace = event.getStackTrace();
            if (trace == null) {
                return List.of();
            }
            var lines = new ArrayList<StackLine>();
            for (var frame : trace.getFrames()) {
                lines.add(line(frame));
            }
            if (trace.isTruncated()) {
                lines.add(CUT);
            }
            var stack = List.copyOf(lines);
            var known = stacks.putIfAbsent(stack, stack);
            return (known == null) ? stack : known;
        }

        private StackLine line(RecordedFrame frame) {
            var method = frame.getMethod();
            // A lambda's class has a number of its own in each run: Shop$$Lambda.0x0000000072041800, or Shop$$Lambda/0x….
            var type = method.getType().getName().replaceFirst("(\\$\\$Lambda).*", "$1");
            var number = Math.max(0, frame.getLineNumber());
            // A recording has no file names; a class's file is most likely named after its outermost class.
            var file = type.substring(type.lastIndexOf('.') + 1).replaceFirst("[$/].*", "") + ".java";
            var line = new StackLine(type, method.getName(), file, number, frame.getType().equals("Native"));
            var known = frames.putIfAbsent(line, line);
            return (known == null) ? line : known;
        }

        FlightRecording done() {
            if (last < first) {
                throw new IllegalArgumentException("it has none of the events decaf4j shows");
            }
            samples.sort(Comparator.comparingLong(Sample::time));
            waits.sort(Comparator.comparingLong(Wait::time));
            loads.sort(Comparator.comparingLong(Load::time));
            heaps.sort(Comparator.comparingLong(Heap::time));
            collections.sort(Comparator.comparingLong(Collection::time));
            threads.sort(Comparator.comparingLong(Count::time));
            thrown.sort(Comparator.comparingLong(Count::time));
            return new FlightRecording(
                new Span(first, last + 1),
                List.copyOf(samples),
                List.copyOf(waits),
                List.copyOf(allocations),
                List.copyOf(loads),
                List.copyOf(heaps),
                List.copyOf(collections),
                List.copyOf(threads),
                List.copyOf(thrown),
                lost
            );
        }
    }

    /**
     * What was recorded in a part of the time; of a wait, how much of it was in that part.
     */
    public FlightRecording within(Span part) {
        return new FlightRecording(
            part,
            samples.stream().filter(each -> part.has(each.time())).toList(),
            waits.stream()
                .map(each -> each.within(part))
                .filter(each -> each.millis() > 0)
                .toList(),
            allocations.stream().filter(each -> part.has(each.time())).toList(),
            loads.stream().filter(each -> part.has(each.time())).toList(),
            heaps.stream().filter(each -> part.has(each.time())).toList(),
            collections.stream().filter(each -> part.has(each.time())).toList(),
            threads.stream().filter(each -> part.has(each.time())).toList(),
            thrown.stream().filter(each -> part.has(each.time())).toList(),
            lostData
        );
    }
}
