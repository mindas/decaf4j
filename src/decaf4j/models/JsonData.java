package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jdk.incubator.json.Json;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonParseException;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * JSON as decaf4j reads and writes it, through the JDK's own JSON API ({@code jdk.incubator.json}): its settings files,
 * and what tools such as {@code gh} print.
 *
 * <p>Files are written pretty-printed, two spaces to a level, with members in the order decaf4j puts them, so they read
 * and diff well; and atomically, so a file is never left half written. Members of a file's top-level object that
 * decaf4j does not write, such as those a newer version wrote, are kept when it is written again.
 *
 * <p>The readers are lenient: a member that is missing or of another kind reads as the fallback given, so a file
 * edited by hand or the output of another version of a tool is read as far as it makes sense, never failing halfway.
 * Only text that is not JSON at all is refused, saying where.
 */
public final class JsonData {

    private static final String INDENT = "  ";

    private JsonData() {
    }

    /**
     * Parses JSON text. Throws {@link IllegalArgumentException}, saying where, when it is not JSON (or has an object
     * with a member named twice).
     */
    public static JsonValue parse(String text) {
        try {
            return Json.parse(text);
        } catch (JsonParseException e) {
            // The JDK counts lines and positions from 0, and says so at the end of its message; editors count from 1.
            var message = e.getMessage().replaceFirst("\\s*Location: line \\d+, position \\d+\\.?$", "");
            var where = " (line " + (e.getErrorLine() + 1) + ", column " + (e.getErrorPosition() + 1) + ")";
            throw new IllegalArgumentException(message + where, e);
        }
    }

    /**
     * The JSON a file holds. Throws when it cannot be read or is not JSON, naming the file and the place.
     */
    public static JsonValue read(Path file) throws IOException {
        var text = Files.readString(file);
        try {
            return parse(text);
        } catch (IllegalArgumentException e) {
            throw new IOException(file.getFileName() + " is not valid JSON: " + e.getMessage(), e);
        }
    }

    /**
     * Writes an object into a file, pretty-printed and atomically, keeping the members of the object the file holds
     * that {@code object} does not have. So {@code object} has every top-level member decaf4j owns, those without a
     * value as JSON {@code null}, or an old value of one would be kept.
     */
    public static void write(Path file, JsonObject object) throws IOException {
        write(file, object, Set.of());
    }

    /**
     * Writes an object into a file as {@link #write(Path, JsonObject)} does, except that the members named in
     * {@code owned} are decaf4j's: one {@code object} leaves out is left out of the file too, rather than kept from it.
     * So a member without a value need not be written as JSON {@code null}.
     */
    public static void write(Path file, JsonObject object, Set<String> owned) throws IOException {
        var members = new LinkedHashMap<String, JsonValue>(object.asMap());
        if (Files.isRegularFile(file)) {
            try {
                for (var entry : read(file).asMap().entrySet()) {
                    if (!owned.contains(entry.getKey())) {
                        members.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
            } catch (IOException | RuntimeException _) {
                // What was there cannot be read: there is nothing of it to keep.
            }
        }
        Files.createDirectories(file.getParent());
        var temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, Json.toDisplayString(JsonObject.of(members), INDENT) + "\n");
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * A member of an object; null when the value is not an object or has no such member.
     */
    public static JsonValue member(JsonValue object, String name) {
        return (object instanceof JsonObject found) ? found.asMap().get(name) : null;
    }

    /**
     * A member as text: a string's own text, a number as written; {@code fallback} for anything else.
     */
    public static String string(JsonValue object, String name, String fallback) {
        return switch (member(object, name)) {
            case JsonString text -> text.asString();
            case JsonNumber number -> number.toString();
            case null, default -> fallback;
        };
    }

    /**
     * A member as a {@code long}: a number that is a whole {@code long}; {@code fallback} for anything else.
     */
    public static long whole(JsonValue object, String name, long fallback) {
        return (member(object, name) instanceof JsonNumber number) ? whole(number, fallback) : fallback;
    }

    /**
     * A value as a {@code long}: a number that is a whole {@code long}; {@code fallback} for anything else.
     */
    public static long whole(JsonValue value, long fallback) {
        if (value instanceof JsonNumber number) {
            try {
                return number.asLong();
            } catch (RuntimeException _) {
                // Not a whole long, such as 1.5 or 1e30.
            }
        }
        return fallback;
    }

    /**
     * A value as JSON text on one line, as protocols that send a message a line need it.
     */
    public static String compact(JsonValue value) {
        return value.toString();
    }

    public static boolean bool(JsonValue object, String name, boolean fallback) {
        return (member(object, name) instanceof JsonBoolean bool) ? bool.asBoolean() : fallback;
    }

    /**
     * A member as an {@code int}: a number that is a whole {@code int}; {@code fallback} for anything else.
     */
    public static int integer(JsonValue object, String name, int fallback) {
        if (member(object, name) instanceof JsonNumber number) {
            try {
                return number.asInt();
            } catch (RuntimeException _) {
                // Not a whole int, such as 1.5 or 1e12.
            }
        }
        return fallback;
    }

    /**
     * A member's own members when it is an object, in its order; empty for anything else.
     */
    public static Map<String, JsonValue> members(JsonValue object, String name) {
        return (member(object, name) instanceof JsonObject found) ? found.asMap() : Map.of();
    }

    /**
     * A member's items when it is an array; empty for anything else.
     */
    public static List<JsonValue> list(JsonValue object, String name) {
        return (member(object, name) instanceof JsonArray array) ? array.asList() : List.of();
    }

    /**
     * The items of a value that is an array; empty for anything else.
     */
    public static List<JsonValue> items(JsonValue value) {
        return (value instanceof JsonArray array) ? array.asList() : List.of();
    }

    /**
     * An object of members, in the order the map gives them; members whose value is null are left out.
     */
    public static JsonObject object(Map<String, ? extends JsonValue> members) {
        var kept = new LinkedHashMap<String, JsonValue>();
        for (var entry : members.entrySet()) {
            if (entry.getValue() != null) {
                kept.put(entry.getKey(), entry.getValue());
            }
        }
        return JsonObject.of(kept);
    }

    /**
     * A string, or null for an empty text, so an object built with {@link #object} leaves the member out.
     */
    public static JsonString text(String value) {
        return ((value == null) || value.isEmpty()) ? null : JsonString.of(value);
    }
}
