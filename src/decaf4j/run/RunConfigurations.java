package decaf4j.run;

import com.google.common.primitives.Ints;
import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import decaf4j.models.ProjectFolder;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * A project's run configurations and the one chosen to run, as kept between sessions in the project's {@code .decaf4j}
 * folder, in {@code run-configurations.json}. {@code selected} is null when there are none.
 */
public value record RunConfigurations(List<RunConfiguration> list, String selected) {

    private static final String FILE = "run-configurations.json";

    /**
     * The top-level members decaf4j writes, which are not kept from the file when it leaves one out. {@code project},
     * the project folder's path, was written while the file was kept outside the project.
     */
    private static final Set<String> OWNED = Set.of("version", "project", "selected", "configurations");

    private static final String FOLDER = "run-configurations";

    /**
     * The version of the JSON layout, which a later layout raises so that it can read this one.
     */
    private static final int VERSION = 1;

    /**
     * How many temporary configurations are kept.
     */
    private static final int MAX_TEMPORARY = 5;

    public RunConfigurations {
        list = List.copyOf(list);
        var known = false;
        for (var each : list) {
            known = known || each.name().equals(selected);
        }
        if (!known) {
            selected = list.isEmpty() ? null : list.getFirst().name();
        }
    }

    public static RunConfigurations empty() {
        return new RunConfigurations(List.of(), null);
    }

    /**
     * The configuration chosen to run, or null when there are none.
     */
    public RunConfiguration selectedConfiguration() {
        return find(selected);
    }

    /**
     * The configuration with a name, or null.
     */
    public RunConfiguration find(String name) {
        return list.stream().filter(each -> each.name().equals(name)).findFirst().orElse(null);
    }

    public RunConfigurations select(String name) {
        return new RunConfigurations(list, name);
    }

    /**
     * Adds a configuration, or replaces the one with its name, and selects it. Of temporary ones, only the last few are
     * kept, as in IntelliJ IDEA.
     */
    public RunConfigurations put(RunConfiguration configuration) {
        var changed = new ArrayList<RunConfiguration>();
        var replaced = false;
        for (var each : list) {
            if (each.name().equals(configuration.name())) {
                changed.add(configuration);
                replaced = true;
            } else {
                changed.add(each);
            }
        }
        if (!replaced) {
            changed.add(configuration);
        }
        var temporary = changed.stream().filter(RunConfiguration::temporary).toList();
        if (temporary.size() > MAX_TEMPORARY) {
            // The oldest goes; the one put is never it, unless it was there before.
            changed.remove(temporary.getFirst().equals(configuration) ? temporary.get(1) : temporary.getFirst());
        }
        return new RunConfigurations(changed, configuration.name());
    }

    /**
     * A name no configuration has yet: {@code base}, else {@code base (2)}, {@code base (3)}...
     */
    public String freeName(String base) {
        var name = base;
        for (var n = 2; find(name) != null; n++) {
            name = base + " (" + n + ")";
        }
        return name;
    }

    /**
     * Where a project folder's configurations are kept: in its {@code .decaf4j} folder.
     */
    public static Path location(Path project) {
        return ProjectFolder.file(project, FILE);
    }

    /**
     * Where an earlier decaf4j kept them, in its config folder; the file is moved to {@link #location} when read.
     */
    static Path formerLocation(Path project) {
        return ConfigFolder.projectFile(FOLDER, project, ".json");
    }

    /**
     * Where a still earlier decaf4j kept them, in its config folder as a properties file; it is read once and replaced
     * by {@link #location}.
     */
    static Path legacyLocation(Path project) {
        return ConfigFolder.projectFile(FOLDER, project, ".properties");
    }

    /**
     * The configurations kept for a project folder; none when nothing was kept. Throws, saying where, when the file
     * cannot be read or is not JSON. A file an earlier decaf4j kept is moved to JSON first.
     */
    public static RunConfigurations load(Path project) throws IOException {
        var file = location(project);
        if (Files.isRegularFile(file)) {
            return fromJson(JsonData.read(file));
        }
        var former = formerLocation(project);
        if (Files.isRegularFile(former)) {
            var moved = fromJson(JsonData.read(former));
            try {
                // Copied first, so members a later decaf4j wrote are kept.
                Files.createDirectories(file.getParent());
                Files.copy(former, file);
                moved.save(project);
                Files.delete(former);
            } catch (IOException _) {
                // The project cannot be written, as when it is read-only: the file stays where it was, to be read again.
                Files.deleteIfExists(file);
            }
            return moved;
        }
        var legacy = legacyLocation(project);
        if (!Files.isRegularFile(legacy)) {
            return empty();
        }
        var moved = parseLegacy(Files.readString(legacy));
        try {
            moved.save(project);
            Files.delete(legacy);
        } catch (IOException _) {
            // As above: read from where it was until the project can be written.
        }
        return moved;
    }

    /**
     * Keeps a project folder's configurations, replacing what was kept.
     */
    public void save(Path project) throws IOException {
        JsonData.write(location(project), toJson(), OWNED);
    }

    /**
     * The configurations as JSON: the one selected, and each configuration's fields, leaving out those that are empty.
     */
    JsonObject toJson() {
        var configurations = new ArrayList<JsonValue>();
        for (var each : list) {
            var members = new LinkedHashMap<String, JsonValue>();
            members.put("name", JsonString.of(each.name()));
            members.put("kind", JsonString.of(each.kind().name()));
            members.put("file", JsonData.text(each.file()));
            members.put("mainClass", JsonData.text(each.mainClass()));
            members.put("programArguments", JsonData.text(each.programArguments()));
            members.put("vmOptions", JsonData.text(each.vmOptions()));
            members.put("workingDirectory", JsonData.text(each.workingDirectory()));
            members.put("environment", JsonData.text(each.environment()));
            members.put("jdkHome", JsonData.text(each.jdkHome()));
            members.put("debugAddress", JsonData.text(each.debugAddress()));
            members.put("tests", JsonData.text(each.tests()));
            members.put("temporary", each.temporary() ? JsonBoolean.of(true) : null);
            configurations.add(JsonData.object(members));
        }
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("version", JsonNumber.of(VERSION));
        members.put("selected", JsonData.text(selected));
        members.put("configurations", JsonArray.of(configurations));
        return JsonData.object(members);
    }

    /**
     * Configurations read from JSON. A configuration without a name is left out; a missing field is empty, and a kind
     * that is not known runs the file as it is.
     */
    static RunConfigurations fromJson(JsonValue json) {
        var list = new ArrayList<RunConfiguration>();
        for (var item : JsonData.list(json, "configurations")) {
            var name = JsonData.string(item, "name", "");
            if (name.isBlank()) {
                continue;
            }
            var configuration = new RunConfiguration(
                name,
                kind(JsonData.string(item, "kind", "")),
                JsonData.string(item, "file", ""),
                JsonData.string(item, "mainClass", ""),
                JsonData.string(item, "programArguments", ""),
                JsonData.string(item, "vmOptions", ""),
                JsonData.string(item, "workingDirectory", ""),
                JsonData.string(item, "environment", ""),
                JsonData.string(item, "jdkHome", ""),
                JsonData.string(item, "debugAddress", ""),
                JsonData.string(item, "tests", ""),
                JsonData.bool(item, "temporary", false)
            );
            list.add(configuration);
        }
        return new RunConfigurations(list, JsonData.string(json, "selected", null));
    }

    /**
     * Configurations as an earlier decaf4j kept them: a properties file with {@code count} and, for each, members
     * named {@code 0.name}, {@code 0.kind} and so on.
     */
    static RunConfigurations parseLegacy(String text) throws IOException {
        var properties = new Properties();
        properties.load(new StringReader(text));
        var list = new ArrayList<RunConfiguration>();
        var count = Ints.tryParse(properties.getProperty("count", "0"));
        if (count == null) {
            throw new IOException("The run configurations file is damaged: its count is not a number");
        }
        for (var i = 0; i < count; i++) {
            var prefix = i + ".";
            var name = properties.getProperty(prefix + "name", "");
            if (name.isBlank()) {
                continue;
            }
            var configuration = new RunConfiguration(
                name,
                kind(properties.getProperty(prefix + "kind")),
                properties.getProperty(prefix + "file"),
                properties.getProperty(prefix + "mainClass"),
                properties.getProperty(prefix + "programArguments"),
                properties.getProperty(prefix + "vmOptions"),
                properties.getProperty(prefix + "workingDirectory"),
                properties.getProperty(prefix + "environment"),
                properties.getProperty(prefix + "jdkHome"),
                properties.getProperty(prefix + "debugAddress")
            );
            list.add(configuration);
        }
        return new RunConfigurations(list, properties.getProperty("selected"));
    }

    private static RunConfiguration.Kind kind(String name) {
        for (var kind : RunConfiguration.Kind.values()) {
            if (kind.name().equals(name)) {
                return kind;
            }
        }
        return RunConfiguration.Kind.SOURCE_FILE;
    }
}
