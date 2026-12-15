package decaf4j.database;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The kinds of database a connection profile connects to, each through the JDBC driver its makers publish, which the
 * user downloads: decaf4j comes with none. Amazon RDS and Aurora, Azure, Google Cloud SQL and the like are PostgreSQL,
 * MySQL or MariaDB servers, connected to as such. {@link #OTHER} is any database with a JDBC driver, given by its URL
 * and driver class, with no query plans.
 */
public enum DatabaseKind {

    POSTGRESQL(
        "PostgreSQL",
        "postgresql",
        5432,
        "org.postgresql.Driver",
        "org.postgresql:postgresql",
        "https://jdbc.postgresql.org/download/",
        "postgresql-",
        "postgres"
    ),
    MYSQL(
        "MySQL",
        "mysql",
        3306,
        "com.mysql.cj.jdbc.Driver",
        "com.mysql:mysql-connector-j",
        "https://dev.mysql.com/downloads/connector/j/",
        "mysql-connector-",
        "root"
    ),
    MARIADB(
        "MariaDB",
        "mariadb",
        3306,
        "org.mariadb.jdbc.Driver",
        "org.mariadb.jdbc:mariadb-java-client",
        "https://mariadb.com/downloads/connectors/connectors-data-access/java8-connector/",
        "mariadb-java-client-",
        "root"
    ),
    OTHER("Other (JDBC URL)", null, 0, null, null, null, null, "");

    private final String label;
    private final String scheme;
    private final int defaultPort;
    private final String driverClass;
    private final String coordinates;
    private final String downloadPage;
    private final String jarPrefix;
    private final String defaultUser;

    DatabaseKind(String label,
                 String scheme,
                 int defaultPort,
                 String driverClass,
                 String coordinates,
                 String downloadPage,
                 String jarPrefix,
                 String defaultUser) {
        this.label = label;
        this.scheme = scheme;
        this.defaultPort = defaultPort;
        this.driverClass = driverClass;
        this.coordinates = coordinates;
        this.downloadPage = downloadPage;
        this.jarPrefix = jarPrefix;
        this.defaultUser = defaultUser;
    }

    public String label() {
        return label;
    }

    /**
     * Its name in decaf4j's files, which never changes.
     */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static DatabaseKind byId(String id, DatabaseKind fallback) {
        for (var kind : values()) {
            if (kind.id().equalsIgnoreCase(id)) {
                return kind;
            }
        }
        return fallback;
    }

    public int defaultPort() {
        return defaultPort;
    }

    public String defaultUser() {
        return defaultUser;
    }

    /**
     * The driver's class, or null for {@link #OTHER}, whose profile names it.
     */
    public String driverClass() {
        return driverClass;
    }

    /**
     * The driver's Maven coordinates (group and artifact), to tell the user what to download; null for {@link #OTHER}.
     */
    public String coordinates() {
        return coordinates;
    }

    /**
     * The page the driver is downloaded from; null for {@link #OTHER}.
     */
    public String downloadPage() {
        return downloadPage;
    }

    /**
     * Whether a jar's file name looks like this kind's driver, as {@code postgresql-42.7.4.jar} does.
     */
    public boolean looksLikeDriver(String fileName) {
        return (jarPrefix != null) &&
            fileName.startsWith(jarPrefix) &&
            fileName.endsWith(".jar") &&
            !fileName.endsWith("-sources.jar") &&
            !fileName.endsWith("-javadoc.jar");
    }

    /**
     * The JDBC URL for a server and database, as the profile dialog fills it in; {@link #OTHER} has none.
     */
    public String url(String host, int port, String database) {
        if (scheme == null) {
            return "";
        }
        var address = (host == null) || host.isBlank() ? "localhost" : host.strip();
        var url = "jdbc:" + scheme + "://" + address + ((port > 0) ? ":" + port : "") + "/";
        return url + ((database == null) ? "" : database.strip());
    }

    /**
     * The driver properties that set an SSL mode, in this kind's driver's own words; none for the driver's default.
     */
    public Map<String, String> sslProperties(SslMode mode) {
        if (mode == SslMode.DEFAULT) {
            return Map.of();
        }
        return switch (this) {
            case POSTGRESQL -> Map.of("sslmode", switch (mode) {
                case DISABLE -> "disable";
                case PREFER -> "prefer";
                case REQUIRE -> "require";
                case VERIFY_CA -> "verify-ca";
                case VERIFY_FULL, DEFAULT -> "verify-full";
            });
            case MYSQL -> Map.of("sslMode", switch (mode) {
                case DISABLE -> "DISABLED";
                case PREFER -> "PREFERRED";
                case REQUIRE -> "REQUIRED";
                case VERIFY_CA -> "VERIFY_CA";
                case VERIFY_FULL, DEFAULT -> "VERIFY_IDENTITY";
            });
            case MARIADB -> switch (mode) {
                case DISABLE, PREFER -> Map.of("sslMode", "disable");
                case REQUIRE -> Map.of("sslMode", "trust");
                case VERIFY_CA -> Map.of("sslMode", "verify-ca");
                case VERIFY_FULL, DEFAULT -> Map.of("sslMode", "verify-full");
            };
            case OTHER -> Map.of();
        };
    }

    /**
     * Properties decaf4j gives the driver unless the profile sets them: a time limit on connecting, so a server that
     * does not answer is given up on, and decaf4j's name, which the server shows among its sessions.
     */
    public Map<String, String> defaultProperties() {
        return switch (this) {
            case POSTGRESQL -> Map.of("connectTimeout", "15", "ApplicationName", "decaf4j");
            case MYSQL -> Map.of("connectTimeout", "15000", "connectionAttributes", "program_name:decaf4j");
            case MARIADB -> Map.of("connectTimeout", "15000");
            case OTHER -> Map.of();
        };
    }

    /**
     * The kinds a user picks from, in order.
     */
    public static List<DatabaseKind> choices() {
        return List.of(values());
    }

    @Override
    public String toString() {
        return label;
    }
}
