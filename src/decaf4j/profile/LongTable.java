package decaf4j.profile;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * A long list of longs outside the Java heap, as {@link IntTable} is of ints.
 *
 * <p>Identity class: it owns memory, given back by {@link #close}.
 */
final class LongTable implements AutoCloseable {

    private Arena arena = Arena.ofShared();
    private MemorySegment memory;
    private long size;

    /**
     * An empty table, with room for {@code capacity} to begin with.
     */
    static LongTable growing(long capacity) {
        return new LongTable(Math.max(1024, capacity), 0);
    }

    /**
     * A table of {@code size} zeros.
     */
    static LongTable zeros(long size) {
        return new LongTable(Math.max(1, size), size);
    }

    private LongTable(long capacity, long size) {
        memory = arena.allocate(capacity * Long.BYTES, Long.BYTES);
        this.size = size;
    }

    long size() {
        return size;
    }

    long get(long index) {
        return memory.getAtIndex(ValueLayout.JAVA_LONG, index);
    }

    void set(long index, long value) {
        memory.setAtIndex(ValueLayout.JAVA_LONG, index, value);
    }

    void add(long value) {
        if (size * Long.BYTES == memory.byteSize()) {
            var bigger = Arena.ofShared();
            var copy = bigger.allocate(memory.byteSize() * 2, Long.BYTES);
            MemorySegment.copy(memory, 0, copy, 0, memory.byteSize());
            arena.close();
            arena = bigger;
            memory = copy;
        }
        set(size++, value);
    }

    /**
     * Leaves only the first {@code newSize}.
     */
    void shorten(long newSize) {
        size = newSize;
    }

    /**
     * Sorts {@code keys}, taken as unsigned, moving {@code values} with them: a radix sort, sixteen bits at a time,
     * passing over those that are the same in every key.
     */
    static void sort(LongTable keys, LongTable values) {
        var count = keys.size;
        var differing = 0L;
        var sorted = true;
        for (var i = 1L; i < count; i++) {
            differing |= keys.get(i) ^ keys.get(0);
            sorted &= Long.compareUnsigned(keys.get(i - 1), keys.get(i)) <= 0;
        }
        if (sorted) {
            return;
        }
        for (var shift = 0; shift < Long.SIZE; shift += Short.SIZE) {
            if (((differing >>> shift) & 0xFFFF) != 0) {
                sortBy(shift, keys, values);
            }
        }
    }

    private static void sortBy(int shift, LongTable keys, LongTable values) {
        var count = keys.size;
        var starts = new long[0x10001];
        for (var i = 0L; i < count; i++) {
            starts[(int) ((keys.get(i) >>> shift) & 0xFFFF) + 1]++;
        }
        for (var i = 1; i < starts.length; i++) {
            starts[i] += starts[i - 1];
        }
        var newKeys = zeros(count);
        var newValues = zeros(count);
        for (var i = 0L; i < count; i++) {
            var key = keys.get(i);
            var place = starts[(int) ((key >>> shift) & 0xFFFF)]++;
            newKeys.set(place, key);
            newValues.set(place, values.get(i));
        }
        keys.takeOver(newKeys);
        values.takeOver(newValues);
    }

    private void takeOver(LongTable other) {
        arena.close();
        arena = other.arena;
        memory = other.memory;
        size = other.size;
    }

    @Override
    public void close() {
        if (arena.scope().isAlive()) {
            arena.close();
        }
    }
}
