package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;

/**
 * A file on disk as decaf4j last read or wrote it: its modification time and size, cheap to compare, and a digest of its
 * bytes, which tells a file written again with the same content (as checking out a branch that has the same version
 * does) from a changed one. An editor keeps one for its file, to notice when something else changes the file under it.
 */
public value record DiskState(long modified, long size, String digest) {

    /**
     * What became of a file since a known state.
     */
    public sealed interface Change permits Unchanged, Changed, Deleted {
    }

    /**
     * The file holds what it held, though it may have been written again: {@code state} is how it is now.
     */
    public value record Unchanged(DiskState state) implements Change {
    }

    /**
     * The file holds something else now: {@code text} is it, or null when it is no longer text, as {@code problem} says.
     */
    public value record Changed(DiskState state, Document.Text text, String problem) implements Change {
    }

    /**
     * The file is gone.
     */
    public value record Deleted() implements Change {
    }

    /**
     * A file's state and its text, read at the same time.
     */
    public value record Contents(DiskState state, Document.Text text) {
    }

    /**
     * Reads a file as an editor opens it: its text, and the state it was read in. Throws when it cannot be read or is
     * binary.
     */
    public static Contents read(Path file) throws IOException {
        // The time is taken before the bytes: a change made while they are read then shows as a newer time.
        var attributes = Files.readAttributes(file, BasicFileAttributes.class);
        var bytes = Files.readAllBytes(file);
        return new Contents(of(attributes, bytes), Document.decode(bytes));
    }

    /**
     * The state of a file decaf4j has just written {@code bytes} to.
     */
    public static DiskState written(Path file, byte[] bytes) throws IOException {
        return of(Files.readAttributes(file, BasicFileAttributes.class), bytes);
    }

    /**
     * What became of a file since {@code known}: its bytes are read only when its time or size differ.
     */
    public static Change check(Path file, DiskState known) {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class);
        } catch (NoSuchFileException _) {
            return new Deleted();
        } catch (IOException e) {
            return new Changed(known, null, e.getMessage());
        }
        if (!attributes.isRegularFile()) {
            return new Deleted();
        }
        if ((known != null) && (modified(attributes) == known.modified()) && (attributes.size() == known.size())) {
            return new Unchanged(known);
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (NoSuchFileException _) {
            return new Deleted();
        } catch (IOException e) {
            return new Changed(known, null, e.getMessage());
        }
        var state = of(attributes, bytes);
        if ((known != null) && state.digest().equals(known.digest())) {
            return new Unchanged(state);
        }
        try {
            return new Changed(state, Document.decode(bytes), null);
        } catch (IOException e) {
            return new Changed(state, null, e.getMessage());
        }
    }

    private static DiskState of(BasicFileAttributes attributes, byte[] bytes) {
        return new DiskState(modified(attributes), bytes.length, digest(bytes));
    }

    private static long modified(BasicFileAttributes attributes) {
        return attributes.lastModifiedTime().to(TimeUnit.NANOSECONDS);
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every JDK has SHA-256", e);
        }
    }
}
