package decaf4j.database;

import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import java.io.IOException;
import java.math.BigInteger;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.sql.Driver;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The JDBC drivers the user chose: jar files they downloaded, for each kind of database (and, for
 * {@link DatabaseKind#OTHER}, each driver class), the same in every project, kept in {@code database-drivers.json} in
 * the config folder. decaf4j comes with no driver; a profile whose driver has not been chosen asks for one, offering
 * the page it is downloaded from and any copy already in the user's Maven or Coursier cache or Downloads folder.
 *
 * <p>A driver is loaded from its jars in a class loader of its own, whose parent is the platform's, so it sees
 * nothing of decaf4j, and it is asked for connections directly rather than through {@code DriverManager}.
 */
public final class Drivers {

    public static final String FILE_NAME = "database-drivers.json";
    private static final int VERSION = 1;

    /**
     * The class loaders made for sets of jars, kept while decaf4j runs: loading a driver again for each connection
     * would load its classes again.
     */
    private static final Map<List<Path>, URLClassLoader> LOADERS = new ConcurrentHashMap<>();

    /**
     * Why a profile's driver cannot be had: none chosen, a jar gone, or no driver in the jars.
     */
    public static final class DriverException extends Exception {

        private final boolean missing;

        DriverException(String message, boolean missing, Throwable cause) {
            super(message, cause);
            this.missing = missing;
        }

        /**
         * Whether the driver was never chosen or its jars are gone, so the user should be asked for it.
         */
        public boolean missing() {
            return missing;
        }
    }

    private Drivers() {
    }

    public static Path location() {
        return ConfigFolder.root().resolve(FILE_NAME);
    }

    /**
     * What a profile's driver is filed under: its kind, or for {@link DatabaseKind#OTHER} its driver class.
     */
    public static String key(ConnectionProfile profile) {
        if (profile.kind() != DatabaseKind.OTHER) {
            return profile.kind().id();
        }
        return "class:" + profile.driverClass().strip();
    }

    /**
     * The jars chosen for a profile's driver, none when not chosen yet.
     */
    public static List<Path> jars(ConnectionProfile profile) {
        return all().getOrDefault(key(profile), List.of());
    }

    /**
     * Chooses the jars of a profile's driver, for every profile of its kind; none forgets them.
     */
    public static synchronized void choose(ConnectionProfile profile, List<Path> jars) throws IOException {
        var all = all();
        if (jars.isEmpty()) {
            all.remove(key(profile));
        } else {
            all.put(key(profile), jars.stream().map(jar -> jar.toAbsolutePath().normalize()).toList());
        }
        var drivers = new LinkedHashMap<String, JsonValue>();
        all.forEach((key, paths) -> {
            var names = paths.stream().map(path -> (JsonValue) JsonString.of(path.toString())).toList();
            drivers.put(key, JsonArray.of(names));
        });
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("drivers", JsonObject.of(drivers));
        JsonData.write(location(), JsonData.object(json));
    }

    private static Map<String, List<Path>> all() {
        var drivers = new TreeMap<String, List<Path>>();
        var file = location();
        if (!Files.isRegularFile(file)) {
            return drivers;
        }
        try {
            if (JsonData.member(JsonData.read(file), "drivers") instanceof JsonObject object) {
                for (var entry : object.asMap().entrySet()) {
                    var paths = new ArrayList<Path>();
                    for (var item : JsonData.items(entry.getValue())) {
                        if (item instanceof JsonString text) {
                            try {
                                paths.add(Path.of(text.asString()));
                            } catch (InvalidPathException _) {
                                // Not a path here: left out.
                            }
                        }
                    }
                    if (!paths.isEmpty()) {
                        drivers.put(entry.getKey(), List.copyOf(paths));
                    }
                }
            }
        } catch (IOException | RuntimeException _) {
            // Unreadable: as if no driver were chosen, so the user is asked again.
        }
        return drivers;
    }

    /**
     * Loads a profile's driver from its jars. Throws, saying what to do, when none were chosen, a jar is gone, or they
     * hold no driver for the profile.
     */
    public static Driver load(ConnectionProfile profile) throws DriverException {
        return load(profile, jars(profile));
    }

    /**
     * Loads a profile's driver from the jars given, as the profile dialog's Test Connection does before they are chosen.
     */
    public static Driver load(ConnectionProfile profile, List<Path> jars) throws DriverException {
        var name = (profile.kind() == DatabaseKind.OTHER) ? "the JDBC driver" : "the " + profile.kind().label() + " JDBC driver";
        if (jars.isEmpty()) {
            throw new DriverException("decaf4j does not come with database drivers: choose " + name + "'s jar", true, null);
        }
        for (var jar : jars) {
            if (!Files.isRegularFile(jar)) {
                throw new DriverException(jar + " is not there any more: choose " + name + "'s jar again", true, null);
            }
        }
        var loader = LOADERS.computeIfAbsent(List.copyOf(jars), Drivers::loader);
        var className = profile.driverClassName();
        if ((className != null) && !className.isBlank()) {
            try {
                var type = Class.forName(className.strip(), true, loader);
                return (Driver) type.getConstructor().newInstance();
            } catch (ReflectiveOperationException | ClassCastException | LinkageError e) {
                throw new DriverException("The jars chosen have no driver class " + className + ": " + e, true, e);
            }
        }
        var url = profile.jdbcUrl();
        try {
            for (var driver : ServiceLoader.load(Driver.class, loader)) {
                if ((driver.getClass().getClassLoader() == loader) && driver.acceptsURL(url)) {
                    return driver;
                }
            }
        } catch (Exception | LinkageError e) {
            throw new DriverException("The jars chosen could not be loaded: " + e, true, e);
        }
        throw new DriverException("No driver in the jars chosen takes " + url + ": name its driver class", true, null);
    }

    private static URLClassLoader loader(List<Path> jars) {
        var urls = new URL[jars.size()];
        for (var i = 0; i < jars.size(); i++) {
            try {
                urls[i] = jars.get(i).toUri().toURL();
            } catch (MalformedURLException e) {
                throw new IllegalArgumentException(jars.get(i) + " cannot be a class path entry", e);
            }
        }
        return new URLClassLoader("jdbc-driver", urls, ClassLoader.getPlatformClassLoader());
    }

    /**
     * Copies of a kind's driver already on this machine, newest version first: in each of {@code repositories} (Maven
     * repositories laid out by group and artifact, as {@code ~/.m2/repository} and Coursier's cache of Maven Central
     * are), and at the top of each of {@code folders} (as {@code ~/Downloads}).
     */
    public static List<Path> found(DatabaseKind kind, List<Path> repositories, List<Path> folders) {
        var found = new ArrayList<Path>();
        if (kind.coordinates() != null) {
            var parts = kind.coordinates().split(":");
            for (var repository : repositories) {
                var artifact = repository.resolve(parts[0].replace('.', '/')).resolve(parts[1]);
                found.addAll(jarsUnder(artifact, kind, 2));
            }
            // PostgreSQL's driver was published as postgresql:postgresql before 9.4.
            if (kind == DatabaseKind.POSTGRESQL) {
                for (var repository : repositories) {
                    found.addAll(jarsUnder(repository.resolve("org/postgresql/postgresql"), kind, 2));
                }
            }
        }
        for (var folder : folders) {
            found.addAll(jarsUnder(folder, kind, 1));
        }
        return found.stream()
            .map(path -> path.toAbsolutePath().normalize())
            .distinct()
            .sorted(Comparator.comparing((Path path) -> path.getFileName().toString(), Drivers::compareVersions).reversed())
            .toList();
    }

    private static List<Path> jarsUnder(Path folder, DatabaseKind kind, int depth) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (var files = Files.find(
            folder,
            depth,
            (path, attributes) -> attributes.isRegularFile() && kind.looksLikeDriver(path.getFileName().toString())
        )) {
            return files.toList();
        } catch (IOException | RuntimeException _) {
            return List.of();
        }
    }

    /**
     * Compares file names by the numbers in them, in order, so {@code 42.10} comes after {@code 42.9}.
     */
    static int compareVersions(String left, String right) {
        var a = left.split("\\D+");
        var b = right.split("\\D+");
        for (var i = 0; i < Math.min(a.length, b.length); i++) {
            if (a[i].isEmpty() || b[i].isEmpty()) {
                continue;
            }
            var compared = new BigInteger(a[i]).compareTo(new BigInteger(b[i]));
            if (compared != 0) {
                return compared;
            }
        }
        return Integer.compare(a.length, b.length);
    }
}
