package decaf4j.history;

import decaf4j.models.ProjectFiles;
import decaf4j.models.ProjectFolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The local history of a project's files: notices what changed in them, by comparing them with what they last held, and
 * answers what a file or a folder was at a moment. The files are those the project tree shows; build output, git's own
 * files and {@code .decaf4j} have no history. Of a binary file, or one over {@link #MAX_FILE_BYTES}, only that it changed
 * is known.
 *
 * <p>Not thread-safe: called from one thread, as its {@link HistoryStore} is.
 */
public final class ProjectHistory implements AutoCloseable {

    public static final int MAX_FILE_BYTES = 2_000_000;

    /**
     * How far into a file a zero byte tells it is binary.
     */
    private static final int BINARY_PROBE = 8000;

    /**
     * How a file or folder was at a moment, or, for a label, the name of the moment: {@code last} is the last entry
     * before it, {@code files} how many files the changes that led to it changed, among those asked about.
     */
    public value record Moment(Entry last, String title, boolean isLabel, int files) {

        public long time() {
            return last.time();
        }
    }

    private final Path root;
    private final HistoryStore store;
    private long batch;

    public ProjectHistory(Path root, HistoryStore store) {
        this.root = root.toAbsolutePath().normalize();
        this.store = store;
        batch = 0;
        for (var entry : store.entries()) {
            if (entry instanceof Entry.Change change) {
                batch = Math.max(batch, change.batch());
            }
        }
    }

    /**
     * Whether the project had no history before this one.
     */
    public boolean isNew() {
        return store.entries().isEmpty();
    }

    /**
     * Compares every file with what it last held: what differs changed for {@code cause}. The first time, takes what the
     * files hold as where their history starts. Stops early when {@code cancelled}.
     */
    public void scan(String cause, BooleanSupplier cancelled) throws IOException {
        var first = isNew();
        var files = ProjectFiles.list(root, false, false, cancelled);
        var there = new HashSet<String>();
        files.forEach(file -> there.add(relative(file)));
        var gone = new ArrayList<Path>();
        for (var entry : store.latest().entrySet()) {
            if ((entry.getValue().kind() != Entry.Kind.DELETED) && !there.contains(entry.getKey())) {
                gone.add(root.resolve(entry.getKey()));
            }
        }
        if (cancelled.getAsBoolean() || (files.size() >= ProjectFiles.MAX_LISTED)) {
            // Not all of them: none can be said to be gone.
            gone.clear();
        }
        gone.addAll(files);
        record(gone, first ? null : cause, first, cancelled);
    }

    /**
     * Takes in files that may have changed, been made or been deleted; of a folder, everything in it.
     */
    public void changed(Collection<Path> paths, String cause) throws IOException {
        var files = new LinkedHashSet<Path>();
        for (var path : paths) {
            var normal = path.toAbsolutePath().normalize();
            if (!normal.startsWith(root) || normal.equals(root) || isLeftOut(normal)) {
                continue;
            }
            if (Files.isDirectory(normal)) {
                files.addAll(ProjectFiles.list(normal, false, false, () -> false));
                continue;
            }
            files.add(normal);
            if (!Files.exists(normal)) {
                // It may have been a folder: the files in it are gone too.
                var prefix = relative(normal) + "/";
                for (var known : store.latest().values()) {
                    if ((known.kind() != Entry.Kind.DELETED) && known.path().startsWith(prefix)) {
                        files.add(root.resolve(known.path()));
                    }
                }
            }
        }
        record(files, cause, false, () -> false);
    }

    /**
     * Keeps a text a file does not hold, such as edits given up before they were saved, as if the file had for a moment,
     * and then what it holds again.
     */
    public void keep(Path file, byte[] bytes, String cause) throws IOException {
        var path = relative(file.toAbsolutePath().normalize());
        var known = store.latest().get(path);
        var digest = store.put(bytes);
        if ((known == null) || digest.equals(known.digest())) {
            return;
        }
        var now = System.currentTimeMillis();
        store.add(new Entry.Change(now, ++batch, path, Entry.Kind.CHANGED, cause, null, digest, bytes.length, 0));
        // As it was known, not read again: the file may be written meanwhile, which is a change of its own.
        store.add(new Entry.Change(
            now,
            ++batch,
            path,
            (known.kind() == Entry.Kind.DELETED) ? Entry.Kind.DELETED : Entry.Kind.CHANGED,
            "Back to the saved text",
            null,
            known.digest(),
            known.size(),
            known.modified()
        ));
    }

    public void label(String text) throws IOException {
        store.add(new Entry.Label(System.currentTimeMillis(), text));
    }

    private void record(Collection<Path> files, String cause, boolean base, BooleanSupplier cancelled) throws IOException {
        var found = new ArrayList<Entry.Change>();
        var now = System.currentTimeMillis();
        var next = batch + 1;
        // By what they held, to tell a file moved from one deleted and another made.
        var deleted = new HashMap<String, Entry.Change>();
        for (var file : files) {
            if (cancelled.getAsBoolean()) {
                break;
            }
            var path = relative(file);
            var known = store.latest().get(path);
            var isKnown = (known != null) && (known.kind() != Entry.Kind.DELETED);
            BasicFileAttributes attributes;
            byte[] bytes;
            try {
                attributes = Files.readAttributes(file, BasicFileAttributes.class);
                if (!attributes.isRegularFile() || (isKnown && isSame(known, attributes))) {
                    continue;
                }
                bytes = (attributes.size() > MAX_FILE_BYTES) ? null : Files.readAllBytes(file);
            } catch (NoSuchFileException _) {
                if (isKnown) {
                    found.add(new Entry.Change(now, next, path, Entry.Kind.DELETED, cause, null, null, 0, 0));
                    if (known.digest() != null) {
                        deleted.put(known.digest(), known);
                    }
                }
                continue;
            } catch (IOException _) {
                // One that cannot be read is as it was, as far as can be told.
                continue;
            }
            var digest = ((bytes == null) || isBinary(bytes)) ? null : store.put(bytes);
            var modified = modified(attributes);
            var kind = isKnown ? Entry.Kind.CHANGED : Entry.Kind.CREATED;
            if (isKnown && (digest != null) && digest.equals(known.digest())) {
                // Written again with what it held: only its time is new, which a scan would else read it for each time.
                continue;
            }
            found.add(new Entry.Change(now, next, path, base ? Entry.Kind.BASE : kind, cause, null, digest, attributes.size(), modified));
        }
        for (var change : found) {
            var moved = (change.kind() == Entry.Kind.CREATED) && (change.digest() != null) ? deleted.remove(change.digest()) : null;
            store.add((moved == null) ? change : new Entry.Change(
                change.time(),
                change.batch(),
                change.path(),
                change.kind(),
                change.cause(),
                moved.path(),
                change.digest(),
                change.size(),
                change.modified()
            ));
        }
        if (!found.isEmpty()) {
            batch = next;
        }
    }

    private static boolean isSame(Entry.Change known, BasicFileAttributes attributes) {
        return (known.size() == attributes.size()) && (known.modified() == modified(attributes));
    }

    private static long modified(BasicFileAttributes attributes) {
        return attributes.lastModifiedTime().to(TimeUnit.MICROSECONDS);
    }

    private static boolean isBinary(byte[] bytes) {
        for (var i = 0; i < Math.min(bytes.length, BINARY_PROBE); i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private boolean isLeftOut(Path file) {
        for (var each : root.relativize(file)) {
            if (ProjectFiles.isIgnored(each) || each.toString().equals(ProjectFolder.NAME)) {
                return true;
            }
        }
        return false;
    }

    private String relative(Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    // Questions.

    /**
     * The paths a file had, newest first, each until the entry it was moved at: the one asked about, and those before it.
     */
    private value record Name(String path, int from, int to) {
    }

    /**
     * What a file or folder was over time, newest first. A file's versions are those of the file it was moved from too;
     * a folder's are the moments anything in it changed. The labels among them are at theirs. For the project folder,
     * everything.
     */
    public List<Moment> moments(Path at) {
        var path = relative(at.toAbsolutePath().normalize());
        var names = names(path);
        var versions = new ArrayList<Moment>();
        var entries = store.entries();
        var known = false;
        for (var i = 0; i < entries.size(); i++) {
            switch (entries.get(i)) {
                case Entry.Label label -> {
                    if (known) {
                        versions.add(new Moment(label, label.text(), true, 0));
                    }
                }
                case Entry.Change change -> {
                    if (!concerns(change, path, names, i)) {
                        continue;
                    }
                    known = true;
                    var last = versions.isEmpty() ? null : versions.getLast();
                    if ((last != null) && (last.last() instanceof Entry.Change before) && (before.batch() == change.batch())) {
                        versions.set(versions.size() - 1, new Moment(change, titleOf(change), false, last.files() + 1));
                    } else {
                        versions.add(new Moment(change, titleOf(change), false, 1));
                    }
                }
            }
        }
        return versions.reversed();
    }

    private static String titleOf(Entry.Change change) {
        if (change.kind() == Entry.Kind.BASE) {
            return "Where the history starts";
        }
        if (change.cause() != null) {
            return change.cause();
        }
        return switch (change.kind()) {
            case CREATED -> "Created";
            case DELETED -> "Deleted";
            default -> "Changed";
        };
    }

    private List<Name> names(String path) {
        var names = new ArrayList<Name>();
        var entries = store.entries();
        var at = path;
        var to = entries.size();
        for (var i = entries.size() - 1; i >= 0; i--) {
            if ((entries.get(i) instanceof Entry.Change change) && change.path().equals(at) && (change.from() != null)) {
                names.add(new Name(at, i, to));
                at = change.from();
                to = i;
            }
        }
        names.add(new Name(at, 0, to));
        return names;
    }

    private static boolean concerns(Entry.Change change, String path, List<Name> names, int index) {
        if (path.isEmpty() || change.path().startsWith(path + "/")) {
            return true;
        }
        for (var name : names) {
            if (change.path().equals(name.path()) && (index >= name.from()) && (index < name.to())) {
                // The deletion under its old name is the move itself.
                return (change.kind() != Entry.Kind.DELETED) || name.path().equals(path);
            }
        }
        return false;
    }

    /**
     * What a file held at a version: its bytes; null when it was not there, or what it held is not kept.
     */
    public byte[] contentAt(Path file, Moment version) throws IOException {
        var end = store.entries().lastIndexOf(version.last());
        var path = relative(file.toAbsolutePath().normalize());
        for (var name : names(path)) {
            for (var i = Math.min(end, name.to() - 1); i >= name.from(); i--) {
                if ((store.entries().get(i) instanceof Entry.Change change) && change.path().equals(name.path())) {
                    return store.read(change.digest());
                }
            }
            if (end >= name.from()) {
                return null;
            }
        }
        return null;
    }

    /**
     * How a file of a folder differs between a version and now.
     */
    public enum Difference {

        /**
         * It is there now, and was not.
         */
        ADDED,
        CHANGED,

        /**
         * It was there, and is not now.
         */
        DELETED
    }

    /**
     * The files of a folder that are not now, by their last noticed state, what they were at a version, by path.
     */
    public Map<Path, Difference> differences(Path folder, Moment version) {
        return differences(folder, stateAt(folder, version), stateAt(folder, null));
    }

    /**
     * What the changes that led to a version did to the files of a folder.
     */
    public Map<Path, Difference> changesOf(Path folder, Moment version) {
        if (!(version.last() instanceof Entry.Change last)) {
            return Map.of();
        }
        var entries = store.entries();
        var first = entries.lastIndexOf(last);
        while ((first > 0) && (entries.get(first - 1) instanceof Entry.Change change) && (change.batch() == last.batch())) {
            first--;
        }
        return differences(folder, stateBefore(folder, first), stateBefore(folder, entries.lastIndexOf(last) + 1));
    }

    private Map<Path, Difference> differences(Path folder, Map<String, Entry.Change> then, Map<String, Entry.Change> now) {
        var found = new TreeMap<Path, Difference>();
        var paths = new HashSet<String>(then.keySet());
        paths.addAll(now.keySet());
        for (var path : paths) {
            var before = then.get(path);
            var after = now.get(path);
            var file = root.resolve(path);
            if (before == null) {
                found.put(file, Difference.ADDED);
            } else if (after == null) {
                found.put(file, Difference.DELETED);
            } else if (!isSameContent(before, after)) {
                found.put(file, Difference.CHANGED);
            }
        }
        return new LinkedHashMap<>(found);
    }

    private static boolean isSameContent(Entry.Change before, Entry.Change after) {
        if ((before.digest() == null) && (after.digest() == null)) {
            return (before.size() == after.size()) && (before.modified() == after.modified());
        }
        return (before.digest() != null) && before.digest().equals(after.digest());
    }

    /**
     * The files of a folder that were there at a version, with their last change until then; now for a null version.
     */
    private Map<String, Entry.Change> stateAt(Path folder, Moment version) {
        var entries = store.entries();
        return stateBefore(folder, (version == null) ? entries.size() : entries.lastIndexOf(version.last()) + 1);
    }

    private Map<String, Entry.Change> stateBefore(Path folder, int end) {
        var path = relative(folder.toAbsolutePath().normalize());
        var state = new HashMap<String, Entry.Change>();
        for (var entry : store.entries().subList(0, end)) {
            if ((entry instanceof Entry.Change change) && (path.isEmpty() || change.path().startsWith(path + "/"))) {
                if (change.kind() == Entry.Kind.DELETED) {
                    state.remove(change.path());
                } else {
                    state.put(change.path(), change);
                }
            }
        }
        return state;
    }

    @Override
    public void close() throws IOException {
        store.close();
    }
}
