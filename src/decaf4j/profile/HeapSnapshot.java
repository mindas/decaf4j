package decaf4j.profile;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import decaf4j.profile.HeapReader.References;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;

/**
 * A heap dump, read and indexed: its objects and classes, what refers to what, and how much memory each object keeps
 * from being freed (its retained size: what the garbage collector would free if the object were gone).
 *
 * <p>An object is known by its index, from 0 to {@link #objectCount()}. References that don't keep an object in memory
 * (weak, soft, phantom and finalizer ones) are left out of retained sizes and of the ways to roots.
 *
 * <p>Sizes are worked out from the classes' fields and how objects lie in memory ({@link HeapLayout}), as the file
 * doesn't have them. The few JDK classes the JVM adds fields of its own to, such as {@code Thread}, come out smaller.
 *
 * <p>Identity class: it holds the file open and memory outside the Java heap until {@link #close}. Reading it is safe from
 * several threads, but not while it is being closed.
 */
public final class HeapSnapshot implements AutoCloseable {

    /**
     * The most bytes of a string or an array of characters that are shown.
     */
    private static final int TEXT_LIMIT = 2000;

    /**
     * The dominator of an object that only weak references, if any, lead to.
     */
    private static final int NONE = -2;

    /**
     * The dominator of an object that nothing but the roots together keeps in memory.
     */
    private static final int ROOTS = -1;

    /**
     * A class with its instances counted.
     *
     * @param shallow   the bytes the instances take themselves
     * @param retained  the bytes that would be freed if all of them were gone
     */
    public value record ClassTotal(HeapClass type, long count, long shallow, long retained) {

        public String name() {
            return type.name();
        }
    }

    /**
     * A field of an object, an element of an array or a static field of a class: its value as text, and the object it
     * refers to, or -1.
     */
    public value record FieldValue(String name, String type, String text, int object) {
    }

    /**
     * An object that refers to another, and the field or element it does so by.
     */
    public value record Referrer(int object, String field, boolean weak) {
    }

    /**
     * A step of the way from an object to a root: the object, the field by which it refers to the one before it (null
     * for the first), and what kind of root it is (null for all but the last).
     */
    public value record PathStep(int object, String field, String root) {
    }

    /**
     * Strings with the same text: how many there are, and the bytes that would be saved with one.
     */
    public value record DuplicateString(String text, int count, long wasted) {
    }

    /**
     * An object, or the objects of one class, that keep a large part of the heap in memory.
     *
     * @param objects      the object alone, or the largest objects of the class
     * @param count        how many objects of the class there are
     * @param retained     the bytes they keep
     * @param accumulator  the object below, or the object itself, where the memory gathers: the last one down the tree
     *                     that keeps most of it; -1 when it is several objects of a class
     */
    public value record Suspect(String className, List<Integer> objects, int count, long retained, int accumulator) {
    }

    /**
     * An object a thread's stack refers to, and the place of the frame that does, 0 the innermost.
     */
    value record Local(int object, int frame) {
    }

    private final Path path;
    private final HeapFile file;
    private final int idSize;
    private final LongTable ids;
    private final LongTable positions;
    private final List<HeapClass> classes;
    private final boolean truncated;
    private final Map<Integer, HeapClass> classByObject = new HashMap<>();
    private final Map<Integer, String> roots = new HashMap<>();
    private final IntTable buckets;
    private final int bucketShift;
    private final List<AutoCloseable> tables = new ArrayList<>();
    private List<HeapThread> threads = List.of();
    private ListMultimap<Integer, Local> locals = ArrayListMultimap.create();
    private final ListMultimap<Integer, Integer> weakReferrers = ArrayListMultimap.create();
    private HeapLayout layout;
    private IntTable types;
    private LongTable outStarts;
    private IntTable outs;
    private LongTable inStarts;
    private IntTable ins;
    private LongTable retained;
    private IntTable dominators;
    private IntTable firstChild;
    private IntTable nextSibling;
    private int firstTop = -1;
    private long reachableBytes;
    private long reachableCount;
    private long weakCount;
    private long unreachableBytes;
    private List<ClassTotal> totals = List.of();

    HeapSnapshot(Path path, HeapFile file, LongTable ids, LongTable positions, List<HeapClass> classes, boolean truncated) {
        this.path = path;
        this.file = file;
        this.ids = ids;
        this.positions = positions;
        this.classes = classes;
        this.truncated = truncated;
        idSize = file.idSize();
        // Addresses lie close together, so a table of where each stretch of them starts finds one in a step or two.
        var span = ids.get(ids.size() - 1) - ids.get(0);
        var shift = 0;
        while ((span >>> shift) > 2 * ids.size()) {
            shift++;
        }
        bucketShift = shift;
        buckets = IntTable.zeros((span >>> shift) + 2);
        var bucket = 0L;
        for (var i = 0L; i < ids.size(); i++) {
            var own = (ids.get(i) - ids.get(0)) >>> shift;
            while (bucket <= own) {
                buckets.set(bucket++, (int) i);
            }
        }
        buckets.set(bucket, (int) ids.size());
        tables.addAll(List.of(ids, positions, buckets));
    }

    /**
     * Reads the heap dump in {@code path}. This takes about ten seconds for each gigabyte, and up to twice the
     * file's size in memory outside the Java heap.
     */
    public static HeapSnapshot open(Path path, Progress progress) throws IOException {
        return HeapReader.read(path, progress);
    }

    public Path path() {
        return path;
    }

    /**
     * The index of the object with that address, or -1.
     */
    int indexOf(long id) {
        var first = ids.get(0);
        if ((id == 0) || (Long.compareUnsigned(id, first) < 0) || (Long.compareUnsigned(id, ids.get(ids.size() - 1)) > 0)) {
            return -1;
        }
        var bucket = (id - first) >>> bucketShift;
        var low = buckets.get(bucket);
        var high = (bucket + 1 < buckets.size()) ? buckets.get(bucket + 1) : (int) ids.size();
        while (low < high) {
            var middle = (low + high) >>> 1;
            var found = ids.get(middle);
            if (found == id) {
                return middle;
            }
            if (Long.compareUnsigned(found, id) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return -1;
    }

    void setTypes(IntTable newTypes) {
        types = newTypes;
        tables.add(newTypes);
        for (var type : classes) {
            if (type.object >= 0) {
                classByObject.put(type.object, type);
            }
        }
    }

    void setLayout(HeapLayout newLayout) {
        layout = newLayout;
    }

    void addRoot(int object, String kind) {
        // An object may be a root for several reasons; that it is a thread, or a class of the JVM's, says the most.
        if (kind.equals("thread") || !roots.containsKey(object)) {
            roots.put(object, kind);
        }
    }

    void setThreads(List<HeapThread> newThreads, ListMultimap<Integer, Local> newLocals) {
        threads = newThreads;
        locals = newLocals;
    }

    /**
     * Follows every reference, then finds what keeps each object in memory and how much each keeps.
     */
    void connect(Progress progress) {
        var count = objectCount();
        followReferences(count, progress);
        progress.at("Finding who refers to what", 0.6);
        turnReferencesRound(count);
        progress.at("Finding what keeps objects in memory", 0.7);
        try (var search = new Dominators(outStarts, outs, inStarts, ins)) {
            roots.keySet().stream().sorted().forEach(search::addRoot);
            var strong = search.count();
            // What only a weak reference leads to is still there, held by nothing else: it is taken as a root of its own.
            for (var object : weakReferrers.keySet().stream().sorted().toList()) {
                if (!search.isReached(object)) {
                    search.addRoot(object);
                }
            }
            progress.at("Finding what keeps objects in memory", 0.75);
            try (var found = search.find()) {
                progress.at("Adding up sizes", 0.9);
                addUp(search, found, strong);
            }
        }
        progress.at("Adding up classes", 0.95);
        totals = classTotals();
        progress.at("Done", 1);
    }

    private void followReferences(int count, Progress progress) {
        outStarts = LongTable.zeros(count + 1L);
        tables.add(outStarts);
        outs = IntTable.growing(2L * count);
        try {
            var references = new References();
            for (var i = 0; i < count; i++) {
                if ((i & 0xFFFFF) == 0) {
                    progress.at("Following references", 0.35 + (0.25 * i / count));
                }
                outStarts.set(i, outs.size());
                references.clear();
                collect(i, references);
                for (var j = 0; j < references.count(); j++) {
                    outs.add(references.get(j));
                }
            }
        } finally {
            tables.add(outs);
        }
        outStarts.set(count, outs.size());
    }

    /**
     * Adds what object {@code i} refers to, its class first; a weak reference's referent is noted aside.
     */
    private void collect(int i, References references) {
        var position = positions.get(i);
        var type = type(i);
        if (type.object >= 0) {
            references.add(type.object);
        }
        switch (file.u1(position)) {
            case HeapReader.CLASS_DUMP -> {
                for (var field : classByObject.get(i).statics) {
                    if (field.type() == HeapClass.REFERENCE) {
                        add(references, file.id(field.position()));
                    }
                }
            }
            case HeapReader.INSTANCE -> {
                var start = instanceStart(position);
                for (var field : type.fields) {
                    if (field.type() != HeapClass.REFERENCE) {
                        continue;
                    }
                    var id = file.id(start + field.offset());
                    if (type.weak && field.name().equals("referent")) {
                        var referent = indexOf(id);
                        if (referent >= 0) {
                            weakReferrers.put(referent, i);
                        }
                    } else {
                        add(references, id);
                    }
                }
            }
            case HeapReader.OBJECT_ARRAY -> {
                var length = arrayLength(position);
                for (var j = 0L; j < length; j++) {
                    add(references, file.id(elementStart(position) + (j * idSize)));
                }
            }
            default -> {
            }
        }
        if (locals.containsKey(i)) {
            for (var local : locals.get(i)) {
                references.add(local.object());
            }
        }
    }

    private void add(References references, long id) {
        var object = indexOf(id);
        if (object >= 0) {
            references.add(object);
        }
    }

    private void turnReferencesRound(int count) {
        inStarts = LongTable.zeros(count + 1L);
        tables.add(inStarts);
        for (var i = 0L; i < outs.size(); i++) {
            var to = outs.get(i) + 1L;
            inStarts.set(to, inStarts.get(to) + 1);
        }
        for (var i = 1L; i <= count; i++) {
            inStarts.set(i, inStarts.get(i) + inStarts.get(i - 1));
        }
        ins = IntTable.zeros(outs.size());
        tables.add(ins);
        try (var next = LongTable.zeros(count + 1L)) {
            for (var i = 0L; i <= count; i++) {
                next.set(i, inStarts.get(i));
            }
            for (var from = 0; from < count; from++) {
                for (var edge = outStarts.get(from); edge < outStarts.get(from + 1L); edge++) {
                    var to = outs.get(edge);
                    var place = next.get(to);
                    ins.set(place, from);
                    next.set(to, place + 1);
                }
            }
        }
    }

    private void addUp(Dominators search, IntTable found, int strong) {
        var count = objectCount();
        retained = LongTable.zeros(count);
        tables.add(retained);
        dominators = IntTable.zeros(count);
        tables.add(dominators);
        firstChild = IntTable.zeros(count);
        tables.add(firstChild);
        nextSibling = IntTable.zeros(count);
        tables.add(nextSibling);
        for (var i = 0; i < count; i++) {
            retained.set(i, shallow(i));
            dominators.set(i, NONE);
            firstChild.set(i, -1);
            nextSibling.set(i, -1);
            if (!search.isReached(i)) {
                unreachableBytes += retained.get(i);
            }
        }
        for (var number = search.count(); number >= 2; number--) {
            var object = search.object(number);
            var above = found.get(number);
            if (above == 1) {
                dominators.set(object, ROOTS);
                nextSibling.set(object, firstTop);
                firstTop = object;
                reachableBytes += retained.get(object);
            } else {
                var dominator = search.object(above);
                dominators.set(object, dominator);
                nextSibling.set(object, firstChild.get(dominator));
                firstChild.set(dominator, object);
                retained.set(dominator, retained.get(dominator) + retained.get(object));
            }
        }
        reachableCount = search.count() - 1L;
        weakCount = search.count() - (long) strong;
    }

    /**
     * Counts each class's instances. What a class retains is added up over those of its instances that no other
     * instance of it keeps in memory, as the others are counted in them.
     */
    private List<ClassTotal> classTotals() {
        var counts = new long[classes.size()];
        var shallows = new long[classes.size()];
        var retaineds = new long[classes.size()];
        var above = new int[classes.size()];
        var at = firstTop;
        while (at >= 0) {
            var type = types.get(at);
            counts[type]++;
            shallows[type] += shallow(at);
            if (above[type]++ == 0) {
                retaineds[type] += retained.get(at);
            }
            if (firstChild.get(at) >= 0) {
                at = firstChild.get(at);
                continue;
            }
            while (at >= 0) {
                above[types.get(at)]--;
                if (nextSibling.get(at) >= 0) {
                    at = nextSibling.get(at);
                    break;
                }
                at = dominators.get(at);
            }
        }
        var found = new ArrayList<ClassTotal>();
        for (var type : classes) {
            if (counts[type.number] > 0) {
                found.add(new ClassTotal(type, counts[type.number], shallows[type.number], retaineds[type.number]));
            }
        }
        found.sort(Comparator.comparingLong(ClassTotal::retained).reversed());
        return List.copyOf(found);
    }

    public int objectCount() {
        return (int) ids.size();
    }

    /**
     * How many objects the program can still reach, and those only weak references lead to.
     */
    public long reachableCount() {
        return reachableCount;
    }

    public long reachableBytes() {
        return reachableBytes;
    }

    /**
     * How many of the {@linkplain #reachableCount() reachable} objects only weak references lead to.
     */
    public long weaklyReachableCount() {
        return weakCount;
    }

    /**
     * The bytes of garbage the dump has, which no size or list includes.
     */
    public long unreachableBytes() {
        return unreachableBytes;
    }

    /**
     * Whether the file ends before the dump does, so objects are missing.
     */
    public boolean isTruncated() {
        return truncated;
    }

    /**
     * The classes with instances, those that retain the most first.
     */
    public List<ClassTotal> classes() {
        return totals;
    }

    public List<HeapThread> threads() {
        return threads.stream()
            .sorted(Comparator.comparingLong((HeapThread thread) -> retained(thread.object())).reversed())
            .toList();
    }

    HeapClass type(int object) {
        return classes.get(types.get(object));
    }

    public String className(int object) {
        return type(object).name();
    }

    /**
     * The name of the class {@code object} stands for, when it is a {@code java.lang.Class}; else null.
     */
    public String classNamedBy(int object) {
        var type = classByObject.get(object);
        return (type == null) ? null : type.name();
    }

    public String address(int object) {
        return "0x" + Long.toHexString(ids.get(object));
    }

    /**
     * The bytes the object takes itself.
     */
    public long shallow(int object) {
        var position = positions.get(object);
        var size = switch (file.u1(position)) {
            case HeapReader.CLASS_DUMP -> layout.header() + staticBytes(object);
            case HeapReader.INSTANCE -> type(object).instanceSize;
            case HeapReader.OBJECT_ARRAY -> layout.arraySize(arrayLength(position), layout.reference());
            default -> layout.arraySize(arrayLength(position), HeapClass.sizeOf(elementType(position), idSize));
        };
        return (size + 7) & ~7;
    }

    private long staticBytes(int object) {
        return classByObject.get(object).statics.stream()
            .filter(field -> !field.name().startsWith("<"))
            .mapToLong(field -> (field.type() == HeapClass.REFERENCE) ? layout.reference() : HeapClass.sizeOf(field.type(), idSize))
            .sum();
    }

    /**
     * The bytes that would be freed if the object were gone: its own, and those of all it alone keeps in memory.
     */
    public long retained(int object) {
        return retained.get(object);
    }

    /**
     * What object keeps this one in memory, all by itself; -1 when none does.
     */
    public int dominator(int object) {
        return Math.max(-1, dominators.get(object));
    }

    /**
     * What {@code object} alone keeps in memory, or for -1 what nothing but the roots does: the largest {@code limit}.
     */
    public List<Integer> dominated(int object, int limit) {
        var largest = new PriorityQueue<Integer>(Comparator.comparingLong(this::retained));
        for (var at = (object < 0) ? firstTop : firstChild.get(object); at >= 0; at = nextSibling.get(at)) {
            keepLargest(largest, at, limit);
        }
        return fromLargest(largest);
    }

    private void keepLargest(PriorityQueue<Integer> largest, int object, int limit) {
        if (largest.size() < limit) {
            largest.add(object);
        } else if (retained(largest.element()) < retained(object)) {
            largest.remove();
            largest.add(object);
        }
    }

    private List<Integer> fromLargest(PriorityQueue<Integer> largest) {
        return largest.stream().sorted(Comparator.comparingLong(this::retained).reversed()).toList();
    }

    /**
     * The class's instances that retain the most, at most {@code limit}.
     */
    public List<Integer> instances(HeapClass type, int limit) {
        var largest = new PriorityQueue<Integer>(Comparator.comparingLong(this::retained));
        forEachObject(object -> types.get(object) == type.number, object -> keepLargest(largest, object, limit));
        return fromLargest(largest);
    }

    private void forEachObject(IntPredicate wanted, IntConsumer action) {
        for (var i = 0; i < objectCount(); i++) {
            if ((dominators.get(i) != NONE) && wanted.test(i)) {
                action.accept(i);
            }
        }
    }

    /**
     * The object's fields, its elements when it is an array (the first {@code limit}), or a class's static fields.
     */
    public List<FieldValue> fields(int object, int limit) {
        var position = positions.get(object);
        var type = type(object);
        var values = new ArrayList<FieldValue>();
        switch (file.u1(position)) {
            case HeapReader.CLASS_DUMP -> {
                for (var field : classByObject.get(object).statics) {
                    if (!field.name().startsWith("<") || (file.id(field.position()) != 0)) {
                        values.add(value(field.name(), field.type(), field.position()));
                    }
                }
            }
            case HeapReader.INSTANCE -> {
                for (var field : type.fields) {
                    values.add(value(field.name(), field.type(), instanceStart(position) + field.offset()));
                }
            }
            default -> {
                var element = (file.u1(position) == HeapReader.OBJECT_ARRAY) ? HeapClass.REFERENCE : elementType(position);
                var start = (element == HeapClass.REFERENCE) ? elementStart(position) : position + 10 + idSize;
                for (var i = 0L; i < Math.min(limit, arrayLength(position)); i++) {
                    values.add(value("[" + i + "]", element, start + (i * HeapClass.sizeOf(element, idSize))));
                }
            }
        }
        for (var local : locals.get(object)) {
            var held = local.object();
            values.add(new FieldValue(localName(object, local.frame()), className(held), describe(held), held));
        }
        return values;
    }

    /**
     * A local variable's name isn't in the dump: it goes by the method it is in.
     */
    private String localName(int thread, int frame) {
        for (var each : threads) {
            if ((each.object() == thread) && (frame >= 0) && (frame < each.stack().size())) {
                var line = each.stack().get(frame);
                return "<local in " + line.className().substring(line.className().lastIndexOf('.') + 1) + "." + line.method() + ">";
            }
        }
        return "<local>";
    }

    private FieldValue value(String name, int type, long position) {
        if (type != HeapClass.REFERENCE) {
            return new FieldValue(name, HeapClass.typeName(type), primitive(type, position), -1);
        }
        var id = file.id(position);
        if (id == 0) {
            return new FieldValue(name, "", "null", -1);
        }
        var object = indexOf(id);
        if (object < 0) {
            return new FieldValue(name, "", "0x" + Long.toHexString(id) + " (not in the dump)", -1);
        }
        return new FieldValue(name, className(object), describe(object), object);
    }

    private String primitive(int type, long position) {
        return switch (type) {
            case 4 -> String.valueOf(file.u1(position) != 0);
            case 5 -> "'" + (char) file.u2(position) + "' (" + file.u2(position) + ")";
            case 6 -> String.valueOf(Float.intBitsToFloat(file.i4(position)));
            case 7 -> String.valueOf(Double.longBitsToDouble(file.i8(position)));
            case 8 -> String.valueOf((byte) file.u1(position));
            case 9 -> String.valueOf((short) file.u2(position));
            case 10 -> String.valueOf(file.i4(position));
            default -> String.valueOf(file.i8(position));
        };
    }

    /**
     * What an object is, beyond its class, in a few words: a string's text, a number's value, a thread's name, a class's
     * name, an array's length, a collection's size; empty when there is nothing to say.
     */
    public String describe(int object) {
        var position = positions.get(object);
        var kind = file.u1(position);
        if (kind == HeapReader.CLASS_DUMP) {
            return classByObject.get(object).name();
        }
        if (kind != HeapReader.INSTANCE) {
            return "length " + arrayLength(position);
        }
        var type = type(object);
        if (type.name().equals("java.lang.String")) {
            return "\"" + text(object) + "\"";
        }
        var name = reference(object, "name");
        if ((name >= 0) && isThread(object)) {
            return "\"" + text(name) + "\"";
        }
        if (type.name().startsWith("java.lang.") && (type.fields.size() == 1) && type.fields.getFirst().name().equals("value")) {
            return primitive(type.fields.getFirst().type(), instanceStart(position));
        }
        var size = type.field("size");
        if ((size != null) && (size.type() == 10)) {
            return "size " + file.i4(instanceStart(position) + size.offset());
        }
        return "";
    }

    private boolean isThread(int object) {
        return type(object).fields.stream().anyMatch(field -> field.name().equals("eetop"))
            || type(object).name().equals("java.lang.VirtualThread")
            || threads.stream().anyMatch(thread -> thread.object() == object);
    }

    /**
     * The object a field refers to, or -1.
     */
    private int reference(int object, String fieldName) {
        var position = positions.get(object);
        var field = type(object).field(fieldName);
        if ((field == null) || (field.type() != HeapClass.REFERENCE) || (file.u1(position) != HeapReader.INSTANCE)) {
            return -1;
        }
        return indexOf(file.id(instanceStart(position) + field.offset()));
    }

    /**
     * A string's text, cut at {@link #TEXT_LIMIT} characters; empty when {@code object} isn't one.
     */
    public String text(int object) {
        var value = reference(object, "value");
        if (value < 0) {
            return "";
        }
        var position = positions.get(value);
        var start = position + 10 + idSize;
        var length = arrayLength(position);
        if (elementType(position) == 5) {
            var text = new StringBuilder();
            for (var i = 0L; i < Math.min(length, TEXT_LIMIT); i++) {
                text.append((char) file.u2(start + (i * 2)));
            }
            return text.toString();
        }
        var coder = type(object).field("coder");
        var utf16 = (coder != null) && (file.u1(instanceStart(positions.get(object)) + coder.offset()) == 1);
        var bytes = file.bytes(start, (int) Math.min(length, utf16 ? 2L * TEXT_LIMIT : TEXT_LIMIT));
        // The JVM keeps UTF-16 in the machine's own byte order, which is little-endian on all it runs on today but s390.
        return new String(bytes, utf16 ? StandardCharsets.UTF_16LE : StandardCharsets.ISO_8859_1);
    }

    /**
     * The objects that refer to {@code object}, at most {@code limit}. That an object is of a class is not counted as
     * referring to it.
     */
    public List<Referrer> referrers(int object, int limit) {
        var found = new ArrayList<Referrer>();
        var seen = new HashSet<Integer>();
        for (var edge = inStarts.get(object); (edge < inStarts.get(object + 1L)) && (found.size() < limit); edge++) {
            var from = ins.get(edge);
            if (seen.add(from)) {
                var field = fieldTo(from, object);
                if (field != null) {
                    found.add(new Referrer(from, field, false));
                }
            }
        }
        for (var from : weakReferrers.get(object)) {
            if (found.size() < limit) {
                found.add(new Referrer(from, "referent", true));
            }
        }
        return found;
    }

    /**
     * The field or element by which {@code from} refers to {@code to}, or null when it is only an instance of it.
     */
    private String fieldTo(int from, int to) {
        var position = positions.get(from);
        var id = ids.get(to);
        switch (file.u1(position)) {
            case HeapReader.CLASS_DUMP -> {
                for (var field : classByObject.get(from).statics) {
                    if ((field.type() == HeapClass.REFERENCE) && (file.id(field.position()) == id)) {
                        return field.name();
                    }
                }
            }
            case HeapReader.INSTANCE -> {
                for (var field : type(from).fields) {
                    if ((field.type() == HeapClass.REFERENCE) && (file.id(instanceStart(position) + field.offset()) == id)) {
                        return field.name();
                    }
                }
            }
            case HeapReader.OBJECT_ARRAY -> {
                for (var i = 0L; i < arrayLength(position); i++) {
                    if (file.id(elementStart(position) + (i * idSize)) == id) {
                        return "[" + i + "]";
                    }
                }
            }
            default -> {
            }
        }
        for (var local : locals.get(from)) {
            if (local.object() == to) {
                return localName(from, local.frame());
            }
        }
        return null;
    }

    /**
     * The shortest ways from {@code object} to roots, each to another root, at most {@code limit}: why it is in memory.
     * Each starts with the object and ends with the root.
     */
    public List<List<PathStep>> pathsToRoots(int object, int limit) {
        var paths = new ArrayList<List<PathStep>>();
        // Where the search came to an object from, plus one; 0 for one it hasn't come to.
        try (var cameFrom = IntTable.zeros(objectCount())) {
            var queue = new ArrayDeque<Integer>();
            queue.add(object);
            cameFrom.set(object, object + 1);
            while (!queue.isEmpty() && (paths.size() < limit)) {
                var at = queue.remove();
                if (roots.containsKey(at)) {
                    paths.add(path(object, at, cameFrom));
                    continue;
                }
                for (var edge = inStarts.get(at); edge < inStarts.get(at + 1L); edge++) {
                    var from = ins.get(edge);
                    if (cameFrom.get(from) == 0) {
                        cameFrom.set(from, at + 1);
                        queue.add(from);
                    }
                }
            }
        }
        return paths;
    }

    private List<PathStep> path(int object, int root, IntTable cameFrom) {
        var steps = new ArrayList<PathStep>();
        for (var at = root; ; at = cameFrom.get(at) - 1) {
            var next = cameFrom.get(at) - 1;
            var field = (at == object) ? null : fieldTo(at, next);
            var kind = (at == root) ? roots.get(at) : null;
            steps.add(new PathStep(at, ((at != object) && (field == null)) ? "<class>" : field, kind));
            if (at == object) {
                return List.copyOf(steps.reversed());
            }
        }
    }

    /**
     * The kind of root the object is, or null when it isn't one.
     */
    public String root(int object) {
        return roots.get(object);
    }

    /**
     * The strings there are several of, those that waste the most first, at most {@code limit}. Strings that share their
     * characters waste only themselves.
     */
    public List<DuplicateString> duplicateStrings(int limit) {
        var string = classes.stream().filter(type -> type.name().equals("java.lang.String")).findFirst().orElse(null);
        if (string == null) {
            return List.of();
        }
        try (var hashes = LongTable.growing(1 << 16); var strings = LongTable.growing(1 << 16)) {
            forEachObject(object -> types.get(object) == string.number, object -> {
                var value = reference(object, "value");
                if (value >= 0) {
                    hashes.add(hash(value));
                    strings.add(object);
                }
            });
            LongTable.sort(hashes, strings);
            var largest = new PriorityQueue<DuplicateString>(Comparator.comparingLong(DuplicateString::wasted));
            var start = 0L;
            for (var i = 1L; i <= hashes.size(); i++) {
                if ((i < hashes.size()) && (hashes.get(i) == hashes.get(start))) {
                    continue;
                }
                if (i - start > 1) {
                    largest.add(duplicate(strings, start, i));
                    if (largest.size() > limit) {
                        largest.remove();
                    }
                }
                start = i;
            }
            return largest.stream().sorted(Comparator.comparingLong(DuplicateString::wasted).reversed()).toList();
        }
    }

    private DuplicateString duplicate(LongTable strings, long start, long end) {
        var first = (int) strings.get(start);
        var values = new HashSet<Integer>();
        var bytes = 0L;
        for (var i = start; i < end; i++) {
            bytes += shallow((int) strings.get(i));
            var value = reference((int) strings.get(i), "value");
            if (values.add(value)) {
                bytes += shallow(value);
            }
        }
        return new DuplicateString(text(first), (int) (end - start), bytes - shallow(first) - shallow(reference(first, "value")));
    }

    private long hash(int array) {
        var position = positions.get(array);
        var start = position + 10 + idSize;
        var bytes = arrayLength(position) * HeapClass.sizeOf(elementType(position), idSize);
        var hash = bytes * 0x9E3779B97F4A7C15L;
        var at = 0L;
        for (; at + 8 <= bytes; at += 8) {
            hash = mix(hash ^ file.i8(start + at));
        }
        for (; at < bytes; at++) {
            hash = mix(hash ^ file.u1(start + at));
        }
        return hash;
    }

    private static long mix(long value) {
        var mixed = (value ^ (value >>> 32)) * 0xD6E8FEB86659FD93L;
        return mixed ^ (mixed >>> 29);
    }

    /**
     * What may be leaking: objects that keep a tenth of the heap or more in memory, and classes whose instances do so
     * together though none does alone; the largest first.
     */
    public List<Suspect> suspects() {
        var threshold = Math.max(1, reachableBytes / 10);
        var found = new ArrayList<Suspect>();
        var byType = new HashMap<Integer, long[]>();
        for (var at = firstTop; at >= 0; at = nextSibling.get(at)) {
            if (retained(at) >= threshold) {
                found.add(new Suspect(className(at), List.of(at), 1, retained(at), accumulator(at)));
            } else {
                var sum = byType.computeIfAbsent(types.get(at), _ -> new long[2]);
                sum[0]++;
                sum[1] += retained(at);
            }
        }
        for (var entry : byType.entrySet()) {
            if (entry.getValue()[1] >= threshold) {
                var type = classes.get(entry.getKey());
                var largest = new PriorityQueue<Integer>(Comparator.comparingLong(this::retained));
                for (var at = firstTop; at >= 0; at = nextSibling.get(at)) {
                    if ((types.get(at) == type.number) && (retained(at) < threshold)) {
                        keepLargest(largest, at, 20);
                    }
                }
                found.add(new Suspect(type.name(), fromLargest(largest), (int) entry.getValue()[0], entry.getValue()[1], -1));
            }
        }
        found.sort(Comparator.comparingLong(Suspect::retained).reversed());
        return List.copyOf(found);
    }

    /**
     * Follows the memory down from {@code object} for as long as one object below keeps most of it.
     */
    private int accumulator(int object) {
        var at = object;
        while (true) {
            var largest = dominated(at, 1);
            if (largest.isEmpty() || (retained(largest.getFirst()) < 0.7 * retained(at))) {
                return at;
            }
            at = largest.getFirst();
        }
    }

    private long instanceStart(long position) {
        return position + 9 + (2L * idSize);
    }

    private long arrayLength(long position) {
        return file.u4(position + 5 + idSize);
    }

    private int elementType(long position) {
        return file.u1(position + 9 + idSize);
    }

    private long elementStart(long position) {
        return position + 9 + (2L * idSize);
    }

    @Override
    public void close() {
        for (var table : tables) {
            switch (table) {
                case IntTable ints -> ints.close();
                case LongTable longs -> longs.close();
                default -> throw new IllegalStateException();
            }
        }
        file.close();
    }
}
