package decaf4j.database;

import decaf4j.models.JsonData;
import decaf4j.models.ProjectFolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * A project's database connection profiles, and which profile each SQL file runs on (with the schema it runs in),
 * kept in its {@code .decaf4j} folder as {@code databases.json}, which the folder's {@code .gitignore} leaves out of
 * git: user names are one person's, and so are the files tied to connections. No password is ever in it.
 *
 * <pre>
 * {
 *   "version": 1,
 *   "profiles": [{"id": "…", "name": "shop", "kind": "postgresql", "host": "localhost", "port": 5432, …}],
 *   "files": {".decaf4j/consoles/shop.sql": {"profile": "…", "schema": "public"}}
 * }
 * </pre>
 *
 * A file's path is relative to the project when it is inside it.
 */
public value record ConnectionProfiles(List<ConnectionProfile> profiles, Map<Path, FileBinding> files) {

    public static final int VERSION = 1;
    public static final String FILE_NAME = "databases.json";
    public static final ConnectionProfiles EMPTY = new ConnectionProfiles(List.of(), Map.of());

    /**
     * The profile a SQL file runs on, and the schema (or MySQL database) it runs in, blank for the profile's own.
     */
    public value record FileBinding(String profileId, String schema) {

        public FileBinding {
            schema = (schema == null) ? "" : schema;
        }
    }

    public ConnectionProfiles {
        profiles = List.copyOf(profiles);
        files = Map.copyOf(files);
    }

    public static Path location(Path project) {
        return ProjectFolder.file(project, FILE_NAME);
    }

    /**
     * A project's profiles, or none when it has none or its file cannot be read.
     */
    public static ConnectionProfiles load(Path project) {
        var file = location(project);
        if (!Files.isRegularFile(file)) {
            return EMPTY;
        }
        try {
            return fromJson(project, JsonData.read(file));
        } catch (IOException | RuntimeException _) {
            return EMPTY;
        }
    }

    public void save(Path project) throws IOException {
        ProjectFolder.create(project);
        JsonData.write(location(project), toJson(project), Set.of("profiles", "files"));
    }

    public ConnectionProfile byId(String id) {
        for (var profile : profiles) {
            if (profile.id().equals(id)) {
                return profile;
            }
        }
        return null;
    }

    /**
     * The list with a profile put in place of the one with its id, or added at the end.
     */
    public ConnectionProfiles with(ConnectionProfile profile) {
        var list = new ArrayList<ConnectionProfile>();
        var replaced = false;
        for (var each : profiles) {
            if (each.id().equals(profile.id())) {
                list.add(profile);
                replaced = true;
            } else {
                list.add(each);
            }
        }
        if (!replaced) {
            list.add(profile);
        }
        return new ConnectionProfiles(list, files);
    }

    /**
     * The list without a profile, and without the files tied to it.
     */
    public ConnectionProfiles without(String id) {
        var list = profiles.stream().filter(profile -> !profile.id().equals(id)).toList();
        var kept = new LinkedHashMap<Path, FileBinding>();
        files.forEach((file, binding) -> {
            if (!binding.profileId().equals(id)) {
                kept.put(file, binding);
            }
        });
        return new ConnectionProfiles(list, kept);
    }

    /**
     * The list with a file tied to a profile and schema, or untied when {@code binding} is null.
     */
    public ConnectionProfiles withFile(Path file, FileBinding binding) {
        var all = new LinkedHashMap<Path, FileBinding>(files);
        var key = file.toAbsolutePath().normalize();
        if (binding == null) {
            all.remove(key);
        } else {
            all.put(key, binding);
        }
        return new ConnectionProfiles(profiles, all);
    }

    /**
     * What a file is tied to, or null; a file tied to a profile since removed is tied to nothing.
     */
    public FileBinding binding(Path file) {
        var binding = files.get(file.toAbsolutePath().normalize());
        return ((binding == null) || (byId(binding.profileId()) == null)) ? null : binding;
    }

    /**
     * A name for a new profile that no other has: {@code base}, else {@code base (2)} and so on.
     */
    public String freeName(String base) {
        var name = base;
        for (var i = 2; nameTaken(name); i++) {
            name = base + " (" + i + ")";
        }
        return name;
    }

    private boolean nameTaken(String name) {
        return profiles.stream().anyMatch(profile -> profile.displayName().equalsIgnoreCase(name));
    }

    public JsonObject toJson(Path project) {
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("profiles", JsonArray.of(profiles.stream().map(profile -> (JsonValue) profile.toJson()).toList()));
        var bound = new LinkedHashMap<String, JsonValue>();
        var root = project.toAbsolutePath().normalize();
        files.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> {
                var file = entry.getKey();
                var key = file.startsWith(root) ? root.relativize(file).toString().replace('\\', '/') : file.toString();
                var member = new LinkedHashMap<String, JsonValue>();
                member.put("profile", JsonString.of(entry.getValue().profileId()));
                member.put("schema", JsonData.text(entry.getValue().schema()));
                bound.put(key, JsonData.object(member));
            });
        json.put("files", bound.isEmpty() ? null : JsonObject.of(bound));
        return JsonData.object(json);
    }

    /**
     * The profiles a file holds; ones that are not objects are left out, as are files whose paths this system cannot
     * take.
     */
    public static ConnectionProfiles fromJson(Path project, JsonValue json) {
        var profiles = new ArrayList<ConnectionProfile>();
        var ids = new ArrayList<String>();
        for (var item : JsonData.list(json, "profiles")) {
            if (item instanceof JsonObject) {
                var profile = ConnectionProfile.fromJson(item);
                if (!ids.contains(profile.id())) {
                    ids.add(profile.id());
                    profiles.add(profile);
                }
            }
        }
        var files = new LinkedHashMap<Path, FileBinding>();
        if (JsonData.member(json, "files") instanceof JsonObject bound) {
            var root = project.toAbsolutePath().normalize();
            for (var entry : bound.asMap().entrySet()) {
                var profileId = JsonData.string(entry.getValue(), "profile", "");
                if (profileId.isBlank()) {
                    continue;
                }
                try {
                    var file = root.resolve(entry.getKey()).normalize();
                    files.put(file, new FileBinding(profileId, JsonData.string(entry.getValue(), "schema", "")));
                } catch (InvalidPathException _) {
                    // Not a path on this system: left out.
                }
            }
        }
        return new ConnectionProfiles(profiles, files);
    }
}
