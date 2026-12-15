package decaf4j.models;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Where decaf4j keeps what the user set up for the IDE and cannot be rebuilt, such as its settings and colour schemes:
 * {@code $XDG_CONFIG_HOME/decaf4j}, or {@code ~/.config/decaf4j}. What is set up for a project is kept in the project,
 * in its {@link ProjectFolder}; an earlier decaf4j kept run configurations and breakpoints here, one file per project
 * folder, and those are moved when read. The {@code decaf4j.config} system property moves it, for tests.
 */
public final class ConfigFolder {

    private ConfigFolder() {
    }

    /**
     * A folder inside the config folder, which may not exist yet.
     */
    public static Path of(String name) {
        return root().resolve(name);
    }

    /**
     * The file in a folder of the config folder where an earlier decaf4j kept what was set up for one project folder:
     * named after the project folder, with a hash of its whole path, so folders of the same name elsewhere had files of
     * their own.
     */
    public static Path projectFile(String folder, Path project, String extension) {
        var path = project.toAbsolutePath().normalize().toString();
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(path.getBytes(StandardCharsets.UTF_8));
            return of(folder).resolve(project.getFileName() + "-" + HexFormat.of().formatHex(digest, 0, 8) + extension);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every JDK has SHA-256", e);
        }
    }

    public static Path root() {
        var configured = System.getProperty("decaf4j.config");
        if ((configured != null) && !configured.isBlank()) {
            return Path.of(configured);
        }
        var xdg = System.getenv("XDG_CONFIG_HOME");
        if ((xdg != null) && !xdg.isBlank()) {
            return Path.of(xdg, "decaf4j");
        }
        return Path.of(System.getProperty("user.home"), ".config", "decaf4j");
    }
}
