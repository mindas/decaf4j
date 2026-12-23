package decaf4j.profile;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import decaf4j.profile.HeapClass.Field;
import decaf4j.profile.HeapClass.StaticField;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads a heap dump in the JDK's HPROF format into a {@link HeapSnapshot}: finds its classes, objects and roots, sorts
 * the objects by address, follows their references, and works out what keeps what in memory.
 *
 * <p>Identity class: it is the state of one reading.
 */
final class HeapReader {

    static final int CLASS_DUMP = 0x20;
    static final int INSTANCE = 0x21;
    static final int OBJECT_ARRAY = 0x22;
    static final int PRIMITIVE_ARRAY = 0x23;

    /**
     * How many objects are looked at to find how the JVM lays them out.
     */
    private static final long LAYOUT_SAMPLE = 200_000;

    private static final Set<String> WEAK_REFERENCES = Set.of(
        "java.lang.ref.WeakReference",
        "java.lang.ref.SoftReference",
        "java.lang.ref.PhantomReference",
        "java.lang.ref.FinalReference"
    );

    /**
     * A root as the file has it: what kind, and for a local variable or a thread, the thread's serial number, and the
     * frame's place in the stack or the stack trace's serial number.
     */
    private value record RawRoot(long id, String kind, int thread, int detail) {
    }

    private value record RawFrame(long method, long source, int classSerial, int line) {
    }

    /**
     * An object's references, reused from one object to the next.
     */
    static final class References {

        private int[] objects = new int[256];
        private int count;

        void clear() {
            count = 0;
        }

        void add(int object) {
            if (count == objects.length) {
                objects = Arrays.copyOf(objects, count * 2);
            }
            objects[count++] = object;
        }

        int count() {
            return count;
        }

        int get(int index) {
            return objects[index];
        }
    }

    private final Path path;
    private final HeapFile file;
    private final int idSize;
    private final Progress progress;
    private final Map<Long, Long> strings = new HashMap<>();
    private final Map<Long, Long> classNames = new HashMap<>();
    private final Map<Integer, Long> classSerials = new HashMap<>();
    private final Map<Long, RawFrame> frames = new HashMap<>();
    private final Map<Integer, long[]> traces = new HashMap<>();
    private final List<RawRoot> rawRoots = new ArrayList<>();
    private final Map<Long, HeapClass> classes = new HashMap<>();
    private final List<HeapClass> classList = new ArrayList<>();
    private final Map<String, HeapClass> byName = new HashMap<>();
    private LongTable ids = LongTable.growing(1 << 16);
    private LongTable positions = LongTable.growing(1 << 16);
    private HeapLayout layout;
    private boolean truncated;

    private HeapReader(Path path, HeapFile file, Progress progress) {
        this.path = path;
        this.file = file;
        this.progress = progress;
        idSize = file.idSize();
    }

    static HeapSnapshot read(Path path, Progress progress) throws IOException {
        var file = new HeapFile(path);
        var reader = new HeapReader(path, file, progress);
        try {
            return reader.read();
        } catch (IOException | RuntimeException | Error e) {
            reader.ids.close();
            reader.positions.close();
            file.close();
            throw e;
        }
    }

    private HeapSnapshot read() throws IOException {
        scan();
        if (ids.size() == 0) {
            throw new IOException(path.getFileName() + " has no objects in it");
        }
        if (ids.size() > Integer.MAX_VALUE - 16) {
            throw new IOException(path.getFileName() + " has more than two billion objects, which decaf4j can't read");
        }
        progress.at("Sorting objects", 0.3);
        LongTable.sort(ids, positions);
        removeRepeated();
        layOutClasses();
        var snapshot = new HeapSnapshot(path, file, ids, positions, classList, truncated);
        try {
            for (var type : classList) {
                type.object = snapshot.indexOf(type.id);
            }
            snapshot.setTypes(typesOf(snapshot));
            addRoots(snapshot);
            snapshot.connect(progress);
            return snapshot;
        } catch (RuntimeException | Error e) {
            snapshot.close();
            throw e;
        }
    }

    /**
     * Goes through the file once, noting where everything is. A file cut short, as when the disk was full, is read as
     * far as it goes.
     */
    private void scan() {
        var position = file.start();
        var next = 0L;
        while (position + 9 <= file.size()) {
            var tag = file.u1(position);
            var length = file.u4(position + 5);
            var body = position + 9;
            var end = body + length;
            if (end > file.size()) {
                truncated = true;
                end = file.size();
            }
            try {
                record(tag, body, end);
            } catch (IndexOutOfBoundsException _) {
                truncated = true;
            }
            position = end;
            if (position >= next) {
                progress.at("Reading objects", 0.3 * position / file.size());
                next = position + (file.size() / 200);
            }
        }
    }

    private void record(int tag, long body, long end) {
        switch (tag) {
            case 0x01 -> strings.put(file.id(body), (body << 24) | Math.min(end - body - idSize, 0xFFFFFF));
            case 0x02 -> {
                classSerials.put(file.i4(body), file.id(body + 4));
                classNames.put(file.id(body + 4), file.id(body + 8 + idSize));
            }
            case 0x04 -> frames.put(
                file.id(body),
                new RawFrame(
                    file.id(body + idSize),
                    file.id(body + (3L * idSize)),
                    file.i4(body + (4L * idSize)),
                    file.i4(body + (4L * idSize) + 4)
                )
            );
            case 0x05 -> {
                var trace = new long[file.i4(body + 8)];
                for (var i = 0; i < trace.length; i++) {
                    trace[i] = file.id(body + 12 + ((long) i * idSize));
                }
                traces.put(file.i4(body), trace);
            }
            case 0x0C, 0x1C -> heapRecords(body, end);
            default -> {
            }
        }
    }

    private void heapRecords(long body, long end) {
        var position = body;
        var next = body + (file.size() / 200);
        while (position < end) {
            position = heapRecord(position);
            if (position >= next) {
                progress.at("Reading objects", 0.3 * position / file.size());
                next = position + (file.size() / 200);
            }
        }
    }

    /**
     * Reads a record of the heap's, and returns where the next one is.
     */
    private long heapRecord(long position) {
        var tag = file.u1(position);
        var body = position + 1;
        switch (tag) {
            case 0xFF -> {
                return root(body, "unknown", 0);
            }
            case 0x01 -> {
                return root(body, "JNI global reference", idSize);
            }
            case 0x02 -> {
                return threadRoot(body, "JNI local reference", 8);
            }
            case 0x03 -> {
                return threadRoot(body, "local variable", 8);
            }
            case 0x04 -> {
                return threadRoot(body, "native stack", 4);
            }
            case 0x05 -> {
                return root(body, "system class", 0);
            }
            case 0x06 -> {
                return threadRoot(body, "thread block", 4);
            }
            case 0x07 -> {
                return root(body, "locked monitor", 0);
            }
            case 0x08 -> {
                return threadRoot(body, "thread", 8);
            }
            case CLASS_DUMP -> {
                addObject(position);
                return readClass(body);
            }
            case INSTANCE -> {
                addObject(position);
                return body + (2L * idSize) + 8 + file.u4(body + (2L * idSize) + 4);
            }
            case OBJECT_ARRAY -> {
                addObject(position);
                return body + (2L * idSize) + 8 + (file.u4(body + idSize + 4) * idSize);
            }
            case PRIMITIVE_ARRAY -> {
                addObject(position);
                return body + idSize + 9 + (file.u4(body + idSize + 4) * HeapClass.sizeOf(file.u1(body + idSize + 8), idSize));
            }
            default -> throw new IndexOutOfBoundsException("unknown record " + tag + " at " + position);
        }
    }

    private void addObject(long position) {
        ids.add(file.id(position + 1));
        positions.add(position);
    }

    private long root(long body, String kind, int more) {
        rawRoots.add(new RawRoot(file.id(body), kind, 0, -1));
        return body + idSize + more;
    }

    private long threadRoot(long body, String kind, int more) {
        rawRoots.add(new RawRoot(file.id(body), kind, file.i4(body + idSize), (more == 8) ? file.i4(body + idSize + 4) : -1));
        return body + idSize + more;
    }

    private long readClass(long body) {
        var id = file.id(body);
        var superId = file.id(body + idSize + 4);
        var statics = new ArrayList<StaticField>();
        var others = List.of("<super>", "<class loader>", "<signers>", "<protection domain>");
        for (var i = 0; i < others.size(); i++) {
            statics.add(new StaticField(others.get(i), HeapClass.REFERENCE, body + ((i + 1L) * idSize) + 4));
        }
        var position = body + (7L * idSize) + 8;
        var constants = file.u2(position);
        position += 2;
        for (var i = 0; i < constants; i++) {
            var type = file.u1(position + 2);
            statics.add(new StaticField("<constant pool>", type, position + 3));
            position += 3 + HeapClass.sizeOf(type, idSize);
        }
        var staticCount = file.u2(position);
        position += 2;
        for (var i = 0; i < staticCount; i++) {
            var type = file.u1(position + idSize);
            statics.add(new StaticField(string(file.id(position)), type, position + idSize + 1));
            position += idSize + 1 + HeapClass.sizeOf(type, idSize);
        }
        var fieldCount = file.u2(position);
        position += 2;
        var declared = new ArrayList<Field>();
        var offset = 0;
        for (var i = 0; i < fieldCount; i++) {
            var type = file.u1(position + idSize);
            declared.add(new Field(string(file.id(position)), type, offset));
            offset += HeapClass.sizeOf(type, idSize);
            position += idSize + 1;
        }
        var name = HeapClass.javaName(string(classNames.getOrDefault(id, 0L)));
        addClass(id, name, superId, statics, declared);
        return position;
    }

    private HeapClass addClass(long id, String name, long superId, List<StaticField> statics, List<Field> declared) {
        var type = new HeapClass(classList.size(), id, name, superId, statics, declared);
        classList.add(type);
        classes.putIfAbsent(id, type);
        byName.putIfAbsent(name, type);
        return type;
    }

    private String string(long id) {
        var place = strings.get(id);
        return (place == null) ? "?" : file.text((place >>> 24) + idSize, (int) (place & 0xFFFFFF));
    }

    /**
     * Leaves out all but the first of an object written more than once.
     */
    private void removeRepeated() {
        var kept = 1L;
        for (var i = 1L; i < ids.size(); i++) {
            if (ids.get(i) != ids.get(kept - 1)) {
                ids.set(kept, ids.get(i));
                positions.set(kept, positions.get(i));
                kept++;
            }
        }
        ids.shorten(kept);
        positions.shorten(kept);
    }

    /**
     * Works out the fields of each class's instances, inherited ones included, and the memory an instance takes: the
     * object's header, then its fields, rounded up to eight bytes.
     */
    private void layOutClasses() {
        for (var type : List.copyOf(classList)) {
            var offset = 0;
            var walked = new HashSet<Long>();
            for (var at = type; (at != null) && walked.add(at.id); at = classes.get(at.superId)) {
                type.weak |= WEAK_REFERENCES.contains(at.name());
                for (var field : at.declared) {
                    type.fields.add(new Field(field.name(), field.type(), offset + field.offset()));
                }
                offset += at.declared.stream().mapToInt(field -> HeapClass.sizeOf(field.type(), idSize)).sum();
            }
        }
        layout = findLayout();
        for (var type : classList) {
            type.instanceSize = layout.instanceSize(type, idSize);
        }
    }

    /**
     * Finds how the JVM laid its objects out, which the file doesn't say. After a garbage collection objects lie side by
     * side, so the layout is the one by which the most of them end where the next begins.
     */
    private HeapLayout findLayout() {
        var best = HeapLayout.LIKELY.getFirst();
        var most = -1;
        for (var candidate : HeapLayout.LIKELY) {
            var fitting = 0;
            for (var i = 1L; i < Math.min(ids.size(), LAYOUT_SAMPLE); i++) {
                var position = positions.get(i - 1);
                if (file.u1(position) == INSTANCE) {
                    var type = classes.get(file.id(position + 5 + idSize));
                    if ((type != null) && (ids.get(i) - ids.get(i - 1) == candidate.instanceSize(type, idSize))) {
                        fitting++;
                    }
                }
            }
            if (fitting > most) {
                best = candidate;
                most = fitting;
            }
        }
        return best;
    }

    /**
     * The number of each object's class.
     */
    private IntTable typesOf(HeapSnapshot snapshot) {
        snapshot.setLayout(layout);
        var classOfClasses = named("java.lang.Class");
        var types = IntTable.zeros(ids.size());
        for (var i = 0L; i < ids.size(); i++) {
            var position = positions.get(i);
            var type = switch (file.u1(position)) {
                case CLASS_DUMP -> classOfClasses;
                case INSTANCE -> classes.get(file.id(position + 5 + idSize));
                case OBJECT_ARRAY -> classes.get(file.id(position + 9 + idSize));
                default -> named(HeapClass.typeName(file.u1(position + 9 + idSize)) + "[]");
            };
            types.set(i, ((type == null) ? named("(class not in the dump)") : type).number);
        }
        return types;
    }

    private HeapClass named(String name) {
        var type = byName.get(name);
        return (type == null) ? addClass(0, name, 0, List.of(), List.of()) : type;
    }

    /**
     * Gives the snapshot its roots and threads. A thread's local variables are taken as held by the thread rather than
     * as roots of their own, so what a thread keeps in memory is counted for it.
     */
    private void addRoots(HeapSnapshot snapshot) {
        var threads = new HashMap<Integer, HeapThread>();
        for (var root : rawRoots) {
            var object = snapshot.indexOf(root.id());
            if (root.kind().equals("thread") && (object >= 0)) {
                threads.put(root.thread(), new HeapThread(object, stack(root.detail())));
            }
        }
        ListMultimap<Integer, HeapSnapshot.Local> locals = ArrayListMultimap.create();
        for (var root : rawRoots) {
            var object = snapshot.indexOf(root.id());
            if (object < 0) {
                continue;
            }
            var thread = threads.get(root.thread());
            var isLocal = root.kind().equals("local variable") || root.kind().equals("JNI local reference");
            if (isLocal && (thread != null)) {
                locals.put(thread.object(), new HeapSnapshot.Local(object, root.detail()));
            } else {
                snapshot.addRoot(object, root.kind());
            }
        }
        snapshot.setThreads(List.copyOf(threads.values()), locals);
    }

    private List<StackLine> stack(int trace) {
        var lines = new ArrayList<StackLine>();
        for (var id : traces.getOrDefault(trace, new long[0])) {
            var frame = frames.get(id);
            if (frame != null) {
                var type = classes.get(classSerials.getOrDefault(frame.classSerial(), 0L));
                var source = (frame.source() == 0) ? null : string(frame.source());
                var name = (type == null) ? "?" : type.name();
                lines.add(new StackLine(name, string(frame.method()), source, Math.max(0, frame.line()), frame.line() == -3));
            }
        }
        return lines;
    }
}
