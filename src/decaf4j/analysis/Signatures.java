package decaf4j.analysis;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * The signatures of a project's classes, kept in a folder of decaf4j's cache so that javac reads what one file uses of
 * the others from class files ({@link SignatureWriter}) rather than from their sources: in a large project the sources
 * one file needs run to thousands, and reading them took seconds each time the file was analysed.
 *
 * <p>The folder holds the class files under {@code classes/}, which javac is given as part of the classpath; where each
 * declaration is in its source under {@code positions/}, so that a declaration read from a class file still leads to
 * its line; and a manifest of the source files written, with the time and size each had. {@link #sync} brings it up to
 * date with the sources, writing only what changed. In between, javac keeps it right on its own: it is given the source
 * roots too, and of a class file and a source for the same class it reads the newer, so a source changed since its
 * class file was written is read as source. A class file is written with its source's time and a millisecond more,
 * and a file open in the editor counts as newer than any.
 *
 * <p>A file whose declarations name a type javac could not find gets no class files, and is read as source, as before.
 *
 * <p>Each setup has a folder of its own ({@link #folder}), so a project leaves one behind when its libraries or release
 * change; {@link #sync} deletes those no window brought up to date for 30 days.
 *
 * <p>Identity class: it keeps the manifest it last read, and what it read of the positions.
 */
public final class Signatures {

    /**
     * What a source file declares, as {@link JavaAnalyzer#signatures} wrote it: its classes' class files by binary
     * name, null when it could not be written, and where its declarations are, by {@link JavaAnalyzer} key.
     */
    public value record Written(Path source, Map<String, byte[]> classes, Map<String, Pos> positions) {
    }

    /**
     * A source file in the manifest: the time and size it had when it was written, whether its class files were, and
     * their binary names.
     */
    private value record Entry(Path source, long modified, long size, boolean complete, List<String> classes) {
    }

    /**
     * How many files javac reads for their signatures at once: enough to share the work, few enough to keep its memory
     * small.
     */
    private static final int BATCH = 500;

    private static final String MANIFEST = "manifest.tsv";

    /**
     * A file whose time says when a folder was last brought up to date, for {@link #prune}.
     */
    private static final String USED = "used";

    /**
     * How long a folder no window brought up to date is kept: one for each setup, a project leaves one behind each time
     * its libraries or release change.
     */
    private static final Duration KEPT = Duration.ofDays(30);

    private final Path folder;
    private Map<Path, Entry> bySource = Map.of();
    private Map<String, Path> sourceByClass = Map.of();
    private FileTime manifestTime;
    private final Map<Path, Map<String, Pos>> positions = new HashMap<>();

    public Signatures(Path folder) {
        this.folder = folder;
    }

    /**
     * The folder for a setup's signatures under {@code root}: one for each set of source roots, classpath and release,
     * as what javac makes of a source depends on all three.
     */
    public static Path folder(Path root, JavaSetup setup) {
        var text = new StringBuilder();
        text.append(setup.release()).append('\n').append(setup.preview()).append('\n');
        for (var each : setup.sourceRoots()) {
            text.append("root ").append(each).append('\n');
        }
        for (var each : setup.classpath()) {
            text.append("jar ").append(each).append('\n');
        }
        return root.resolve(hash(text.toString()));
    }

    /**
     * The folder of class files, for javac's classpath.
     */
    public Path classes() {
        return folder.resolve("classes");
    }

    /**
     * Reads the manifest again if it changed since it was last read.
     */
    void refresh() {
        var manifest = folder.resolve(MANIFEST);
        FileTime time;
        try {
            time = Files.getLastModifiedTime(manifest);
        } catch (IOException _) {
            time = null;
        }
        if ((time == null) ? (manifestTime == null) : time.equals(manifestTime)) {
            return;
        }
        manifestTime = time;
        bySource = (time == null) ? Map.of() : readManifest(manifest);
        var classes = new HashMap<String, Path>();
        for (var entry : bySource.values()) {
            for (var name : entry.classes()) {
                classes.put(name, entry.source());
            }
        }
        sourceByClass = classes;
        positions.clear();
    }

    /**
     * The source file a class written here was declared in, by its binary name; null for a class not written here.
     */
    Path sourceOf(String binaryName) {
        return sourceByClass.get(binaryName);
    }

    /**
     * Where a declaration of a source file written here is, by its {@link JavaAnalyzer} key; null when that is not known.
     */
    Pos position(Path source, String key) {
        if (key == null) {
            return null;
        }
        var known = positions.computeIfAbsent(source, this::readPositions);
        return known.get(key);
    }

    /**
     * Brings the signatures up to date with {@code javaFiles}, the project's Java files: writes those of the files new
     * or changed since they were written, with {@code analyzer}, whose classpath has {@link #classes()}, and takes away
     * those of files gone. Files whose signatures could not be written are tried again when files come or go, as the
     * type they missed may have come. {@code done} hears how many files have been written so far. Throws
     * {@link CancellationException} when {@code cancelled} turns true; what was written by then is kept. Returns how
     * many files it wrote. Folders beside this one that no window brought up to date for 30 days are deleted first.
     */
    public int sync(JavaAnalyzer analyzer, List<Path> javaFiles, BooleanSupplier cancelled, IntConsumer done) throws IOException {
        Files.createDirectories(folder);
        Files.write(folder.resolve(USED), new byte[0]);
        prune(folder.getParent(), KEPT);
        refresh();
        var entries = new LinkedHashMap<Path, Entry>(bySource);
        var present = new HashSet<Path>();
        var stamps = new HashMap<Path, long[]>();
        var stale = new LinkedHashSet<Path>();
        var filesCame = false;
        for (var file : javaFiles) {
            var name = file.getFileName().toString();
            if (name.equals("module-info.java") || name.equals("package-info.java")) {
                continue;
            }
            var key = file.toAbsolutePath().normalize();
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(key, BasicFileAttributes.class);
            } catch (IOException _) {
                continue;
            }
            present.add(key);
            stamps.put(key, new long[] {attributes.lastModifiedTime().toMillis(), attributes.size()});
            var entry = entries.get(key);
            if (entry == null) {
                filesCame = true;
                stale.add(key);
            } else if ((entry.modified() != attributes.lastModifiedTime().toMillis()) || (entry.size() != attributes.size())) {
                stale.add(key);
            }
        }
        var gone = false;
        for (var entry : List.copyOf(entries.values())) {
            if (!present.contains(entry.source())) {
                removeOutputs(entry, List.of());
                entries.remove(entry.source());
                gone = true;
            }
        }
        if (filesCame || gone) {
            for (var entry : entries.values()) {
                if (!entry.complete()) {
                    stale.add(entry.source());
                }
            }
        }
        var written = 0;
        var toWrite = List.copyOf(stale);
        for (var from = 0; from < toWrite.size(); from += BATCH) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
            var batch = toWrite.subList(from, Math.min(toWrite.size(), from + BATCH));
            for (var result : analyzer.signatures(batch, cancelled)) {
                var stamp = stamps.get(result.source());
                if (stamp == null) {
                    continue;
                }
                var entry = store(result, stamp[0], stamp[1], entries.get(result.source()));
                entries.put(entry.source(), entry);
            }
            written += batch.size();
            writeManifest(entries);
            done.accept(written);
        }
        if (gone && (written == 0)) {
            writeManifest(entries);
        }
        refresh();
        return written;
    }

    /**
     * Writes a file's class files and positions, and takes away the class files it no longer declares.
     */
    private Entry store(Written result, long modified, long size, Entry before) throws IOException {
        var names = (result.classes() == null) ? List.<String>of() : List.copyOf(result.classes().keySet());
        if (before != null) {
            removeOutputs(before, names);
        }
        if (result.classes() == null) {
            Files.deleteIfExists(positionsFile(result.source()));
            return new Entry(result.source(), modified, size, false, List.of());
        }
        // Newer than the source by a millisecond, so javac takes it, until the source changes.
        var time = FileTime.fromMillis(modified + 1);
        for (var each : result.classes().entrySet()) {
            write(classFile(each.getKey()), each.getValue(), time);
        }
        var lines = new StringBuilder();
        for (var each : result.positions().entrySet()) {
            var pos = each.getValue();
            lines.append(each.getKey()).append('\t').append(pos.line()).append('\t').append(pos.column()).append('\n');
        }
        write(positionsFile(result.source()), lines.toString().getBytes(StandardCharsets.UTF_8), null);
        return new Entry(result.source(), modified, size, true, names);
    }

    private void removeOutputs(Entry entry, List<String> kept) throws IOException {
        for (var name : entry.classes()) {
            if (!kept.contains(name)) {
                Files.deleteIfExists(classFile(name));
            }
        }
        if (kept.isEmpty()) {
            Files.deleteIfExists(positionsFile(entry.source()));
        }
    }

    private Path classFile(String binaryName) {
        return classes().resolve(binaryName.replace('.', '/') + ".class");
    }

    private Path positionsFile(Path source) {
        return folder.resolve("positions").resolve(hash(source.toString()) + ".tsv");
    }

    /**
     * Writes a file whole or not at all, so that javac or another window never reads half of one; with {@code time},
     * it gets that time.
     */
    private static void write(Path file, byte[] bytes, FileTime time) throws IOException {
        Files.createDirectories(file.getParent());
        var temporary = Files.createTempFile(file.getParent(), ".writing-", ".tmp");
        try {
            Files.write(temporary, bytes);
            if (time != null) {
                Files.setLastModifiedTime(temporary, time);
            }
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException _) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void writeManifest(Map<Path, Entry> entries) throws IOException {
        var text = new StringBuilder("decaf4j-signatures 1\n");
        for (var entry : entries.values()) {
            text.append(entry.source())
                .append('\t').append(entry.modified())
                .append('\t').append(entry.size())
                .append('\t').append(entry.complete() ? '1' : '0')
                .append('\t').append(String.join(",", entry.classes()))
                .append('\n');
        }
        write(folder.resolve(MANIFEST), text.toString().getBytes(StandardCharsets.UTF_8), null);
    }

    private static Map<Path, Entry> readManifest(Path manifest) {
        var entries = new LinkedHashMap<Path, Entry>();
        try {
            var lines = Files.readAllLines(manifest, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !lines.getFirst().equals("decaf4j-signatures 1")) {
                return Map.of();
            }
            for (var line : lines.subList(1, lines.size())) {
                var parts = line.split("\t", -1);
                if (parts.length != 5) {
                    continue;
                }
                var source = Path.of(parts[0]);
                var classes = parts[4].isEmpty() ? List.<String>of() : List.of(parts[4].split(","));
                entries.put(source, new Entry(source, Long.parseLong(parts[1]), Long.parseLong(parts[2]), parts[3].equals("1"), classes));
            }
        } catch (IOException | RuntimeException _) {
            // A manifest that cannot be read is written again by the next sync.
            return Map.of();
        }
        return entries;
    }

    private Map<String, Pos> readPositions(Path source) {
        var found = new HashMap<String, Pos>();
        try {
            for (var line : Files.readAllLines(positionsFile(source), StandardCharsets.UTF_8)) {
                var parts = line.split("\t", -1);
                if (parts.length == 3) {
                    found.put(parts[0], new Pos(Integer.parseInt(parts[1]), Integer.parseInt(parts[2])));
                }
            }
        } catch (IOException | RuntimeException _) {
            // Not written, or written again meanwhile: the declarations are found at their class instead.
            return Map.of();
        }
        return found;
    }

    /**
     * Deletes the folders under {@code root} that were not brought up to date for {@code age}, as no window uses them.
     */
    static void prune(Path root, Duration age) throws IOException {
        var oldest = FileTime.from(Instant.now().minus(age));
        try (var folders = Files.list(root)) {
            for (var folder : folders.filter(Files::isDirectory).toList()) {
                var used = folder.resolve(USED);
                var time = Files.exists(used) ? Files.getLastModifiedTime(used) : Files.getLastModifiedTime(folder);
                if (time.compareTo(oldest) < 0) {
                    MoreFiles.deleteRecursively(folder, RecursiveDeleteOption.ALLOW_INSECURE);
                }
            }
        }
    }

    private static String hash(String text) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
