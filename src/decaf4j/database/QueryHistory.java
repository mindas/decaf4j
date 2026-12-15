package decaf4j.database;

import decaf4j.models.JsonData;
import decaf4j.models.ProjectFolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * A project's query history: the statements run on its connections, newest first, at most {@link #MAX} of them, with
 * when, on which profile, how long they took and what they came to; and the values last given for each named
 * parameter, offered again the next time it is asked for. Kept in the project's {@code .decaf4j} folder as
 * {@code database-history.json}, which its {@code .gitignore} leaves out of git. A statement run again moves up
 * rather than being listed twice.
 */
public value record QueryHistory(List<Entry> entries, Map<String, SqlParameters.Value> parameters) {

    public static final int VERSION = 1;
    public static final int MAX = 500;
    public static final String FILE_NAME = "database-history.json";
    public static final QueryHistory EMPTY = new QueryHistory(List.of(), Map.of());

    /**
     * One statement run: {@code outcome} says what it came to, as "5 rows" or the server's error.
     */
    public value record Entry(Instant time,
                              String profileId,
                              String profileName,
                              String statement,
                              long millis,
                              boolean failed,
                              String outcome) {
    }

    public QueryHistory {
        entries = List.copyOf(entries.subList(0, Math.min(entries.size(), MAX)));
        parameters = Map.copyOf(parameters);
    }

    public static Path location(Path project) {
        return ProjectFolder.file(project, FILE_NAME);
    }

    public static QueryHistory load(Path project) {
        var file = location(project);
        if (!Files.isRegularFile(file)) {
            return EMPTY;
        }
        try {
            return fromJson(JsonData.read(file));
        } catch (IOException | RuntimeException _) {
            return EMPTY;
        }
    }

    public void save(Path project) throws IOException {
        ProjectFolder.create(project);
        JsonData.write(location(project), toJson(), Set.of("entries", "parameters"));
    }

    /**
     * The history with a statement run put first; the same statement on the same profile listed before is taken out.
     */
    public QueryHistory with(Entry entry) {
        var list = new ArrayList<Entry>();
        list.add(entry);
        for (var each : entries) {
            if (!(each.statement().strip().equals(entry.statement().strip()) && each.profileId().equals(entry.profileId()))) {
                list.add(each);
            }
        }
        return new QueryHistory(list, parameters);
    }

    /**
     * The history with values given for named parameters remembered.
     */
    public QueryHistory withParameters(Map<String, SqlParameters.Value> given) {
        var all = new LinkedHashMap<String, SqlParameters.Value>(parameters);
        all.putAll(given);
        return new QueryHistory(entries, all);
    }

    /**
     * The entries whose statement holds every word of {@code filter}, ignoring case; all when it is blank.
     */
    public List<Entry> matching(String filter) {
        var words = filter.toLowerCase(Locale.ROOT).strip().split("\\s+");
        return entries.stream()
            .filter(entry -> {
                var text = entry.statement().toLowerCase(Locale.ROOT);
                for (var word : words) {
                    if (!text.contains(word)) {
                        return false;
                    }
                }
                return true;
            })
            .toList();
    }

    public JsonObject toJson() {
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        var items = new ArrayList<JsonValue>();
        for (var entry : entries) {
            var item = new LinkedHashMap<String, JsonValue>();
            item.put("time", JsonString.of(entry.time().toString()));
            item.put("profile", JsonString.of(entry.profileId()));
            item.put("profileName", JsonData.text(entry.profileName()));
            item.put("statement", JsonString.of(entry.statement()));
            item.put("millis", JsonNumber.of(entry.millis()));
            item.put("failed", entry.failed() ? JsonBoolean.of(true) : null);
            item.put("outcome", JsonData.text(entry.outcome()));
            items.add(JsonData.object(item));
        }
        json.put("entries", JsonArray.of(items));
        var values = new LinkedHashMap<String, JsonValue>();
        parameters.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var value = new LinkedHashMap<String, JsonValue>();
            value.put("value", JsonString.of(entry.getValue().text()));
            value.put("kind", JsonString.of(entry.getValue().kind().name().toLowerCase(Locale.ROOT)));
            values.put(entry.getKey(), JsonObject.of(value));
        });
        json.put("parameters", values.isEmpty() ? null : JsonObject.of(values));
        return JsonData.object(json);
    }

    public static QueryHistory fromJson(JsonValue json) {
        var entries = new ArrayList<Entry>();
        for (var item : JsonData.list(json, "entries")) {
            var statement = JsonData.string(item, "statement", "");
            if (statement.isBlank()) {
                continue;
            }
            Instant time;
            try {
                time = Instant.parse(JsonData.string(item, "time", ""));
            } catch (DateTimeParseException _) {
                time = Instant.EPOCH;
            }
            var millis = JsonData.member(item, "millis") instanceof JsonNumber number ? number.asLong() : 0L;
            entries.add(new Entry(
                time,
                JsonData.string(item, "profile", ""),
                JsonData.string(item, "profileName", ""),
                statement,
                millis,
                JsonData.bool(item, "failed", false),
                JsonData.string(item, "outcome", "")
            ));
        }
        var parameters = new LinkedHashMap<String, SqlParameters.Value>();
        if (JsonData.member(json, "parameters") instanceof JsonObject values) {
            for (var entry : values.asMap().entrySet()) {
                parameters.put(entry.getKey(), new SqlParameters.Value(
                    JsonData.string(entry.getValue(), "value", ""),
                    SqlParameters.Kind.byName(JsonData.string(entry.getValue(), "kind", ""))
                ));
            }
        }
        return new QueryHistory(entries, parameters);
    }
}
