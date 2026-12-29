package decaf4j.flight;

import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonValue;

/**
 * The servers programs were recorded on, the last one first, kept in decaf4j's config folder ({@code servers.json}). It has
 * no passwords, as decaf4j never has one.
 */
public value record Servers(List<Server> list) {

    private static final int KEPT = 20;

    private static final int VERSION = 1;

    public Servers {
        list = List.copyOf(list);
    }

    private static Path location() {
        return ConfigFolder.root().resolve("servers.json");
    }

    /**
     * The servers kept; none when the file is missing or cannot be read.
     */
    public static Servers load() {
        if (!Files.isRegularFile(location())) {
            return new Servers(List.of());
        }
        try {
            var servers = JsonData.list(JsonData.read(location()), "servers").stream()
                .map(each -> new Server(
                    JsonData.string(each, "destination", ""),
                    JsonData.string(each, "jump", ""),
                    JsonData.bool(each, "sudo", false)
                ))
                .filter(each -> !each.isLocal())
                .toList();
            return new Servers(servers);
        } catch (IOException _) {
            return new Servers(List.of());
        }
    }

    /**
     * These with {@code server} first, in place of what was kept for the same destination.
     */
    public Servers with(Server server) {
        var changed = new ArrayList<>(list);
        changed.removeIf(each -> each.destination().equals(server.destination()));
        if (!server.isLocal()) {
            changed.addFirst(server);
        }
        return new Servers(changed.subList(0, Math.min(KEPT, changed.size())));
    }

    public void save() throws IOException {
        var servers = new ArrayList<JsonValue>();
        for (var each : list) {
            var members = new LinkedHashMap<String, JsonValue>();
            members.put("destination", JsonData.text(each.destination()));
            members.put("jump", JsonData.text(each.jump()));
            members.put("sudo", each.sudo() ? JsonBoolean.of(true) : null);
            servers.add(JsonData.object(members));
        }
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("servers", JsonArray.of(servers));
        JsonData.write(location(), JsonData.object(json));
    }
}
