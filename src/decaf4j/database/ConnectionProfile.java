package decaf4j.database;

import decaf4j.models.JsonData;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * How to connect to one database: what kind it is, its server, database and user, how its password is kept, SSL,
 * and driver properties; {@code url}, when not blank, is used as it is in place of the one built from the server's
 * address (as for {@link DatabaseKind#OTHER}, or a driver wrapper's URL). {@code initSql} runs each time it connects
 * (as {@code SET search_path = app}); {@code schema} is the schema or database consoles start in. A read-only profile
 * connects read-only and refuses statements that change anything; a production one is shown in red and asks before
 * running them. {@code timeLimit} is how many seconds a statement may run before the server stops it, 0 for no limit;
 * it guards against a query left running on a server after decaf4j has gone. The password is never part of a profile.
 *
 * <p>{@code id} names it for good, in saved passwords and in the files consoles are tied to, so it can be renamed.
 */
public value record ConnectionProfile(String id,
                                      String name,
                                      DatabaseKind kind,
                                      String host,
                                      int port,
                                      String database,
                                      String user,
                                      PasswordStorage passwordStorage,
                                      SslMode ssl,
                                      String url,
                                      String driverClass,
                                      Map<String, String> properties,
                                      String initSql,
                                      String schema,
                                      boolean readOnly,
                                      boolean production,
                                      int timeLimit) {

    /**
     * The seconds a statement may run unless a profile says otherwise: long enough for real work, short enough that a
     * query nobody waits for any more does not load a server for days.
     */
    public static final int DEFAULT_TIME_LIMIT = 300;

    public ConnectionProfile {
        id = blankTo(id, UUID.randomUUID().toString());
        name = blankTo(name, "");
        kind = (kind == null) ? DatabaseKind.POSTGRESQL : kind;
        host = blankTo(host, "");
        database = blankTo(database, "");
        user = blankTo(user, "");
        passwordStorage = (passwordStorage == null) ? PasswordStorage.ASK : passwordStorage;
        ssl = (ssl == null) ? SslMode.DEFAULT : ssl;
        url = blankTo(url, "");
        driverClass = blankTo(driverClass, "");
        properties = (properties == null) ? Map.of() : Map.copyOf(new TreeMap<>(properties));
        initSql = blankTo(initSql, "");
        schema = blankTo(schema, "");
        timeLimit = Math.max(timeLimit, 0);
    }

    /**
     * A new profile for a kind of database on this machine, as the New Connection dialog starts it.
     */
    public static ConnectionProfile fresh(DatabaseKind kind) {
        return new ConnectionProfile(
            null,
            "",
            kind,
            "localhost",
            kind.defaultPort(),
            "",
            kind.defaultUser(),
            PasswordStorage.ASK,
            SslMode.DEFAULT,
            "",
            "",
            Map.of(),
            "",
            "",
            false,
            false,
            DEFAULT_TIME_LIMIT
        );
    }

    /**
     * The URL the driver is given: the profile's own, or the one built from its server's address.
     */
    public String jdbcUrl() {
        return url.isBlank() ? kind.url(host, port, database) : url.strip();
    }

    /**
     * The name shown: the profile's own, or its user, server and database.
     */
    public String displayName() {
        if (!name.isBlank()) {
            return name;
        }
        if (kind == DatabaseKind.OTHER) {
            return url.isBlank() ? "New connection" : url;
        }
        var where = (host.isBlank() ? "localhost" : host) + (database.isBlank() ? "" : "/" + database);
        return user.isBlank() ? where : user + "@" + where;
    }

    /**
     * The driver's class: the profile's, or its kind's.
     */
    public String driverClassName() {
        return driverClass.isBlank() ? kind.driverClass() : driverClass;
    }

    /**
     * The properties the driver is given, without the password: decaf4j's defaults, the SSL mode's, then the profile's
     * own, which win.
     */
    public Map<String, String> driverProperties() {
        var all = new LinkedHashMap<String, String>(kind.defaultProperties());
        all.putAll(kind.sslProperties(ssl));
        all.putAll(properties);
        if (!user.isBlank()) {
            all.put("user", user);
        }
        return all;
    }

    public ConnectionProfile withName(String newName) {
        return new ConnectionProfile(
            id,
            newName,
            kind,
            host,
            port,
            database,
            user,
            passwordStorage,
            ssl,
            url,
            driverClass,
            properties,
            initSql,
            schema,
            readOnly,
            production,
            timeLimit
        );
    }

    /**
     * A copy under a new id, as Duplicate makes.
     */
    public ConnectionProfile copy(String newName) {
        return new ConnectionProfile(
            null,
            newName,
            kind,
            host,
            port,
            database,
            user,
            passwordStorage,
            ssl,
            url,
            driverClass,
            properties,
            initSql,
            schema,
            readOnly,
            production,
            timeLimit
        );
    }

    public JsonObject toJson() {
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("id", JsonString.of(id));
        json.put("name", JsonData.text(name));
        json.put("kind", JsonString.of(kind.id()));
        json.put("host", JsonData.text(host));
        json.put("port", (port > 0) ? JsonNumber.of(port) : null);
        json.put("database", JsonData.text(database));
        json.put("user", JsonData.text(user));
        json.put("passwordStorage", JsonString.of(passwordStorage.id()));
        json.put("ssl", (ssl == SslMode.DEFAULT) ? null : JsonString.of(ssl.id()));
        json.put("url", JsonData.text(url));
        json.put("driverClass", JsonData.text(driverClass));
        if (!properties.isEmpty()) {
            var props = new LinkedHashMap<String, JsonValue>();
            properties.forEach((key, value) -> props.put(key, JsonString.of(value)));
            json.put("properties", JsonObject.of(props));
        }
        json.put("initSql", JsonData.text(initSql));
        json.put("schema", JsonData.text(schema));
        json.put("readOnly", readOnly ? JsonBoolean.of(true) : null);
        json.put("production", production ? JsonBoolean.of(true) : null);
        json.put("timeLimit", (timeLimit == DEFAULT_TIME_LIMIT) ? null : JsonNumber.of(timeLimit));
        return JsonData.object(json);
    }

    public static ConnectionProfile fromJson(JsonValue json) {
        var props = new TreeMap<String, String>();
        if (JsonData.member(json, "properties") instanceof JsonObject object) {
            for (var entry : object.asMap().entrySet()) {
                if (entry.getValue() instanceof JsonString text) {
                    props.put(entry.getKey(), text.asString());
                }
            }
        }
        var kind = DatabaseKind.byId(JsonData.string(json, "kind", ""), DatabaseKind.POSTGRESQL);
        return new ConnectionProfile(
            JsonData.string(json, "id", null),
            JsonData.string(json, "name", ""),
            kind,
            JsonData.string(json, "host", ""),
            JsonData.integer(json, "port", 0),
            JsonData.string(json, "database", ""),
            JsonData.string(json, "user", ""),
            PasswordStorage.byId(JsonData.string(json, "passwordStorage", "")),
            SslMode.byId(JsonData.string(json, "ssl", "")),
            JsonData.string(json, "url", ""),
            JsonData.string(json, "driverClass", ""),
            props,
            JsonData.string(json, "initSql", ""),
            JsonData.string(json, "schema", ""),
            JsonData.bool(json, "readOnly", false),
            JsonData.bool(json, "production", false),
            JsonData.integer(json, "timeLimit", DEFAULT_TIME_LIMIT)
        );
    }

    private static String blankTo(String value, String fallback) {
        return ((value == null) || value.isBlank()) ? fallback : value;
    }

    @Override
    public String toString() {
        return displayName();
    }
}
