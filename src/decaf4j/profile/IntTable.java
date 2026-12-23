package decaf4j.profile;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * A long list of ints outside the Java heap. A heap dump has tens of millions of objects, and what is kept for each
 * would not fit in decaf4j's own heap, nor should its garbage collector have to deal with it.
 *
 * <p>Identity class: it owns memory, given back by {@link #close}.
 */
final class IntTable implements AutoCloseable {

    private Arena arena = Arena.ofShared();
    private MemorySegment memory;
    private long size;

    /**
     * An empty table, with room for {@code capacity} to begin with.
     */
    static IntTable growing(long capacity) {
        return new IntTable(Math.max(1024, capacity), 0);
    }

    /**
     * A table of {@code size} zeros.
     */
    static IntTable zeros(long size) {
        return new IntTable(Math.max(1, size), size);
    }

    private IntTable(long capacity, long size) {
        memory = arena.allocate(capacity * Integer.BYTES, Integer.BYTES);
        this.size = size;
    }

    long size() {
        return size;
    }

    int get(long index) {
        return memory.getAtIndex(ValueLayout.JAVA_INT, index);
    }

    void set(long index, int value) {
        memory.setAtIndex(ValueLayout.JAVA_INT, index, value);
    }

    void add(int value) {
        if (size * Integer.BYTES == memory.byteSize()) {
            var bigger = Arena.ofShared();
            var copy = bigger.allocate(memory.byteSize() * 2, Integer.BYTES);
            MemorySegment.copy(memory, 0, copy, 0, memory.byteSize());
            arena.close();
            arena = bigger;
            memory = copy;
        }
        set(size++, value);
    }

    @Override
    public void close() {
        if (arena.scope().isAlive()) {
            arena.close();
        }
    }
}
