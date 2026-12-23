package decaf4j.profile;

import java.util.List;

/**
 * How a JVM lays objects out in memory, which depends on its version and flags: the bytes of an object's header, of an
 * array's header with its length, and of a reference.
 */
value record HeapLayout(int header, int arrayHeader, int reference) {

    /**
     * The layouts the JDK has, the usual ones first: compressed references with compact headers (the default from
     * JDK 28 on) and without, then full references, as in heaps of 32 GB and more, the same two ways, and with
     * uncompressed class pointers too. A 32-bit JVM's is as the second.
     */
    static final List<HeapLayout> LIKELY = List.of(
        new HeapLayout(12, 16, 4),
        new HeapLayout(8, 12, 4),
        new HeapLayout(12, 16, 8),
        new HeapLayout(8, 12, 8),
        new HeapLayout(16, 24, 8)
    );

    int instanceSize(HeapClass type, int idSize) {
        var size = header;
        for (var field : type.fields) {
            size += (field.type() == HeapClass.REFERENCE) ? reference : HeapClass.sizeOf(field.type(), idSize);
        }
        return (size + 7) & ~7;
    }

    /**
     * An array's bytes, before rounding up to eight: its elements start where their size lets them.
     */
    long arraySize(long length, int elementSize) {
        var start = (elementSize == 8) ? (arrayHeader + 7) & ~7 : arrayHeader;
        return start + (length * elementSize);
    }
}
