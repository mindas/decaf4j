package decaf4j.profile;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * An HPROF file, mapped into memory: the bytes, big-endian, that a heap dump's records are read from.
 *
 * <p>Identity class: it holds the file mapped until it is closed.
 */
final class HeapFile implements AutoCloseable {

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);

    private final Arena arena = Arena.ofShared();
    private final MemorySegment memory;
    private final int idSize;
    private final long start;

    HeapFile(Path file) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.READ)) {
            memory = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size(), arena);
            var header = "JAVA PROFILE 1.0.";
            if ((memory.byteSize() < 32) || !text(0, header.length()).equals(header)) {
                throw new IOException(file.getFileName() + " is not a heap dump (HPROF)");
            }
            var end = header.length();
            while (memory.get(ValueLayout.JAVA_BYTE, end) != 0) {
                end++;
            }
            idSize = i4(end + 1);
            if ((idSize != 4) && (idSize != 8)) {
                throw new IOException(file.getFileName() + " has identifiers of " + idSize + " bytes, which decaf4j can't read");
            }
            start = end + 13L;
        } catch (IOException | RuntimeException e) {
            arena.close();
            throw e;
        }
    }

    long size() {
        return memory.byteSize();
    }

    int idSize() {
        return idSize;
    }

    /**
     * Where the first record is.
     */
    long start() {
        return start;
    }

    int u1(long position) {
        return memory.get(ValueLayout.JAVA_BYTE, position) & 0xFF;
    }

    int u2(long position) {
        return memory.get(SHORT, position) & 0xFFFF;
    }

    int i4(long position) {
        return memory.get(INT, position);
    }

    long u4(long position) {
        return memory.get(INT, position) & 0xFFFFFFFFL;
    }

    long i8(long position) {
        return memory.get(LONG, position);
    }

    long id(long position) {
        return (idSize == 8) ? i8(position) : u4(position);
    }

    String text(long position, int length) {
        return new String(bytes(position, length), StandardCharsets.UTF_8);
    }

    byte[] bytes(long position, int length) {
        return memory.asSlice(position, length).toArray(ValueLayout.JAVA_BYTE);
    }

    @Override
    public void close() {
        if (arena.scope().isAlive()) {
            arena.close();
        }
    }
}
