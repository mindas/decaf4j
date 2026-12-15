package decaf4j.models;

import java.nio.file.Path;

/**
 * Where decaf4j keeps what it can rebuild: {@code $XDG_CACHE_HOME/decaf4j}, or {@code ~/.cache/decaf4j}, the same
 * folder build.sh downloads the JDK to. The {@code decaf4j.cache} system property moves it, for tests.
 */
public final class CacheFolder {

    private CacheFolder() {
    }

    /**
     * A folder inside the cache, which may not exist yet.
     */
    public static Path of(String name) {
        return root().resolve(name);
    }

    public static Path root() {
        var configured = System.getProperty("decaf4j.cache");
        if ((configured != null) && !configured.isBlank()) {
            return Path.of(configured);
        }
        var xdg = System.getenv("XDG_CACHE_HOME");
        if ((xdg != null) && !xdg.isBlank()) {
            return Path.of(xdg, "decaf4j");
        }
        return Path.of(System.getProperty("user.home"), ".cache", "decaf4j");
    }
}
