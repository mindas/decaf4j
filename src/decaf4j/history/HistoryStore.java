package decaf4j.history;

import decaf4j.models.JsonData;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * What a project's files held over time, in a folder of its own that only the user can read: {@code entries.jsonl}, a JSON
 * object a line for each change and label, in the order they came, and {@code contents}, the files' contents, compressed,
 * each once whatever number of changes it is in. Both only grow while they are open, so a crash loses at most what was
 * being written; opening leaves out what is older than wanted.
 *
 * <p>Identity class: it holds the open files. Not thread-safe: its user calls it from one thread. One decaf4j at a time
 * writes a project's history; opening it in another fails.
 */
public final class HistoryStore implements AutoCloseable {

    private static final String ENTRIES = "entries.jsonl";
    private static final String CONTENTS = "contents";
    private static final int DIGEST_BYTES = 32;
    private static final int HEADER_BYTES = DIGEST_BYTES + Integer.BYTES;

    private final Path folder;
    private final long maxBytes;

    /**
     * When the contents are next to be shrunk: past the most they may take, or past what they still take after that.
     */
    private long shrinkAt;
    private final List<Entry> entries = new ArrayList<>();

    /**
     * Where each content is in the contents file, by its digest.
     */
    private final Map<String, Long> places = new HashMap<>();

    /**
     * The last change of each file, by path.
     */
    private final Map<String, Entry.Change> latest = new HashMap<>();
    private FileChannel lock;
    private FileChannel log;
    private FileChannel contents;

    /**
     * Opens the history in {@code folder}, making it when there is none, without what is older than {@code cutoff}
     * (milliseconds since 1970) but for what each file held then; and, when its contents take more than {@code maxBytes},
     * without as much more of the oldest as it takes. Throws when another decaf4j has it open.
     */
    public HistoryStore(Path folder, long cutoff, long maxBytes) throws IOException {
        this.folder = folder;
        this.maxBytes = maxBytes;
        shrinkAt = maxBytes;
        Files.createDirectories(folder);
        if (Files.getFileStore(folder).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
        lock = FileChannel.open(folder.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            if (lock.tryLock() == null) {
                throw new IOException("another decaf4j keeps it");
            }
        } catch (OverlappingFileLockException _) {
            lock.close();
            throw new IOException("another window keeps it");
        } catch (IOException e) {
            lock.close();
            throw e;
        }
        try {
            load();
            forget(cutoff);
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private void load() throws IOException {
        contents = FileChannel.open(
            folder.resolve(CONTENTS),
            StandardOpenOption.CREATE,
            StandardOpenOption.READ,
            StandardOpenOption.WRITE
        );
        places.clear();
        var header = ByteBuffer.allocate(HEADER_BYTES);
        var at = 0L;
        while (at + HEADER_BYTES <= contents.size()) {
            header.clear();
            readFully(contents, header, at);
            var digest = HexFormat.of().formatHex(header.array(), 0, DIGEST_BYTES);
            var length = header.getInt(DIGEST_BYTES);
            if ((length < 0) || (at + HEADER_BYTES + length > contents.size())) {
                break;
            }
            places.put(digest, at);
            at += HEADER_BYTES + length;
        }
        // What was being written when decaf4j died is taken off.
        contents.truncate(at);
        entries.clear();
        latest.clear();
        var file = folder.resolve(ENTRIES);
        if (Files.exists(file)) {
            for (var line : Files.readString(file).split("\n")) {
                var entry = parse(line);
                if (entry != null) {
                    keep(entry);
                }
            }
        }
        log = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        if (log.size() > 0) {
            // A line cut short before must not run into the next.
            log.write(ByteBuffer.wrap(new byte[] {'\n'}));
        }
    }

    private void keep(Entry entry) {
        entries.add(entry);
        if (entry instanceof Entry.Change change) {
            latest.put(change.path(), change);
        }
    }

    /**
     * Everything kept, oldest first.
     */
    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    /**
     * The last change of each file, by path; that of a deleted file says so.
     */
    public Map<String, Entry.Change> latest() {
        return Collections.unmodifiableMap(latest);
    }

    /**
     * Adds an entry, with the content its digest names already kept ({@link #put}).
     */
    public void add(Entry entry) throws IOException {
        var buffer = ByteBuffer.wrap((JsonData.compact(toJson(entry)) + "\n").getBytes(StandardCharsets.UTF_8));
        while (buffer.hasRemaining()) {
            log.write(buffer);
        }
        keep(entry);
    }

    /**
     * Keeps a content, unless it is kept already, and returns its digest.
     */
    public String put(byte[] bytes) throws IOException {
        var digest = digest(bytes);
        if (!places.containsKey(digest)) {
            if (contents.size() > shrinkAt) {
                shrink();
                shrinkAt = Math.max(maxBytes, contents.size() + (maxBytes / 4));
            }
            append(digest, compress(bytes));
        }
        return digest;
    }

    private void append(String digest, byte[] compressed) throws IOException {
        var at = contents.size();
        var buffer = ByteBuffer.allocate(HEADER_BYTES + compressed.length);
        buffer.put(HexFormat.of().parseHex(digest)).putInt(compressed.length).put(compressed).flip();
        while (buffer.hasRemaining()) {
            contents.write(buffer, at + buffer.position());
        }
        places.put(digest, at);
    }

    /**
     * The content a digest names; null when it is not kept.
     */
    public byte[] read(String digest) throws IOException {
        var at = (digest == null) ? null : places.get(digest);
        if (at == null) {
            return null;
        }
        try (var in = new GZIPInputStream(new ByteArrayInputStream(compressed(at)))) {
            return in.readAllBytes();
        }
    }

    private byte[] compressed(long at) throws IOException {
        var length = ByteBuffer.allocate(Integer.BYTES);
        readFully(contents, length, at + DIGEST_BYTES);
        var bytes = ByteBuffer.allocate(length.getInt(0));
        readFully(contents, bytes, at + HEADER_BYTES);
        return bytes.array();
    }

    private static void readFully(FileChannel channel, ByteBuffer into, long from) throws IOException {
        while (into.hasRemaining()) {
            var count = channel.read(into, from + into.position());
            if (count < 0) {
                throw new IOException("The local history's contents end too soon");
            }
        }
    }

    /**
     * How many bytes the contents take.
     */
    public long size() throws IOException {
        return contents.size();
    }

    /**
     * Forgets what is older than {@code cutoff}, but for the last thing known of each file still there; rewrites the
     * files only when that is something.
     */
    private void forget(long cutoff) throws IOException {
        var remaining = since(cutoff);
        if (remaining.size() < entries.size()) {
            rewrite(remaining);
        }
        if (contents.size() > maxBytes) {
            shrink();
        }
    }

    /**
     * The entries since {@code cutoff}, after what each file held then.
     */
    private List<Entry> since(long cutoff) {
        var before = new LinkedHashMap<String, Entry.Change>();
        var kept = new ArrayList<Entry>();
        for (var entry : entries) {
            if (entry.time() >= cutoff) {
                kept.add(entry);
            } else if (entry instanceof Entry.Change change) {
                before.remove(change.path());
                if (change.kind() != Entry.Kind.DELETED) {
                    before.put(change.path(), change);
                }
            }
        }
        var remaining = new ArrayList<Entry>(before.values().stream().map(Entry.Change::asBase).toList());
        remaining.addAll(kept);
        return remaining;
    }

    /**
     * Forgets the older half of the changes, again and again until the contents take half of what they may.
     */
    private void shrink() throws IOException {
        while (contents.size() > maxBytes / 2) {
            var changes = entries.stream().filter(entry -> !isBase(entry)).toList();
            var remaining = changes.isEmpty() ? entries : since(changes.get(changes.size() / 2).time() + 1);
            if (remaining.size() >= entries.size()) {
                return;
            }
            rewrite(remaining);
        }
    }

    private static boolean isBase(Entry entry) {
        return (entry instanceof Entry.Change change) && (change.kind() == Entry.Kind.BASE);
    }

    /**
     * Writes the history anew with only {@code wanted} entries and the contents they name.
     */
    private void rewrite(List<Entry> wanted) throws IOException {
        var newContents = folder.resolve(CONTENTS + ".new");
        var newLog = folder.resolve(ENTRIES + ".new");
        var lines = new StringBuilder();
        var written = new HashMap<String, Boolean>();
        try (var out = FileChannel.open(
            newContents,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE
        )) {
            for (var entry : wanted) {
                lines.append(JsonData.compact(toJson(entry))).append('\n');
                var digest = (entry instanceof Entry.Change change) ? change.digest() : null;
                var at = (digest == null) ? null : places.get(digest);
                if ((at != null) && (written.put(digest, true) == null)) {
                    var bytes = compressed(at);
                    var buffer = ByteBuffer.allocate(HEADER_BYTES + bytes.length);
                    buffer.put(HexFormat.of().parseHex(digest)).putInt(bytes.length).put(bytes).flip();
                    while (buffer.hasRemaining()) {
                        out.write(buffer);
                    }
                }
            }
        }
        Files.writeString(newLog, lines);
        contents.close();
        log.close();
        // The contents first: an entry whose content is missing only cannot be shown.
        Files.move(newContents, folder.resolve(CONTENTS), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Files.move(newLog, folder.resolve(ENTRIES), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        load();
    }

    private static JsonValue toJson(Entry entry) {
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("time", JsonNumber.of(entry.time()));
        switch (entry) {
            case Entry.Label(_, var text) -> members.put("label", JsonString.of(text));
            case Entry.Change change -> {
                members.put("batch", JsonNumber.of(change.batch()));
                members.put("path", JsonString.of(change.path()));
                members.put("kind", JsonString.of(change.kind().name().toLowerCase()));
                members.put("cause", JsonData.text(change.cause()));
                members.put("from", JsonData.text(change.from()));
                members.put("digest", JsonData.text(change.digest()));
                members.put("size", JsonNumber.of(change.size()));
                members.put("modified", JsonNumber.of(change.modified()));
            }
        }
        return JsonData.object(members);
    }

    /**
     * The entry a line holds; null for one cut short, or of a kind this decaf4j does not know.
     */
    private static Entry parse(String line) {
        if (line.isBlank()) {
            return null;
        }
        try {
            var json = JsonData.parse(line);
            var time = JsonData.whole(json, "time", 0);
            var label = JsonData.string(json, "label", null);
            if (label != null) {
                return new Entry.Label(time, label);
            }
            return new Entry.Change(
                time,
                JsonData.whole(json, "batch", 0),
                JsonData.string(json, "path", ""),
                Entry.Kind.valueOf(JsonData.string(json, "kind", "").toUpperCase()),
                JsonData.string(json, "cause", null),
                JsonData.string(json, "from", null),
                JsonData.string(json, "digest", null),
                JsonData.whole(json, "size", 0),
                JsonData.whole(json, "modified", 0)
            );
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private static byte[] compress(byte[] bytes) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(out)) {
            gzip.write(bytes);
        }
        return out.toByteArray();
    }

    public static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every JDK has SHA-256", e);
        }
    }

    @Override
    public void close() throws IOException {
        for (var channel : new FileChannel[] {log, contents, lock}) {
            if (channel != null) {
                channel.close();
            }
        }
    }
}
