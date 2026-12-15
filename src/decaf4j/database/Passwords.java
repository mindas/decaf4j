package decaf4j.database;

import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The passwords of profiles whose password is kept: those saved, in {@code database-passwords.json} in the user's
 * config folder (never in a project, so never in git), which only its owner may read on a system with POSIX file
 * permissions; it is not encrypted. Passwords kept until decaf4j closes are only in memory. Both go by the profile's
 * id.
 */
public final class Passwords {

    public static final String FILE_NAME = "database-passwords.json";
    private static final int VERSION = 1;

    /**
     * Passwords typed for profiles that keep them until decaf4j closes.
     */
    private static final Map<String, String> REMEMBERED = new ConcurrentHashMap<>();

    private Passwords() {
    }

    public static Path location() {
        return ConfigFolder.root().resolve(FILE_NAME);
    }

    /**
     * The password kept for a profile, as its storage says: null when there is none to give and the user must be
     * asked; empty for a profile without a password.
     */
    public static String find(ConnectionProfile profile) {
        return switch (profile.passwordStorage()) {
            case NONE -> "";
            case ASK -> null;
            case SESSION -> REMEMBERED.get(profile.id());
            case SAVED -> saved().get(profile.id());
        };
    }

    /**
     * Keeps a password the user typed for a profile, as its storage says, forgetting it everywhere else.
     */
    public static void keep(ConnectionProfile profile, String password) throws IOException {
        REMEMBERED.remove(profile.id());
        if (profile.passwordStorage() == PasswordStorage.SESSION) {
            REMEMBERED.put(profile.id(), password);
        }
        save(profile.id(), (profile.passwordStorage() == PasswordStorage.SAVED) ? password : null);
    }

    /**
     * Forgets a profile's password, as when it is deleted or its password was refused.
     */
    public static void forget(String profileId) throws IOException {
        REMEMBERED.remove(profileId);
        save(profileId, null);
    }

    /**
     * Whether a password is saved on disk for a profile.
     */
    public static boolean isSaved(String profileId) {
        return saved().containsKey(profileId);
    }

    private static Map<String, String> saved() {
        var file = location();
        var passwords = new TreeMap<String, String>();
        if (!Files.isRegularFile(file)) {
            return passwords;
        }
        try {
            if (JsonData.member(JsonData.read(file), "passwords") instanceof JsonObject object) {
                for (var entry : object.asMap().entrySet()) {
                    if (entry.getValue() instanceof JsonString text) {
                        passwords.put(entry.getKey(), text.asString());
                    }
                }
            }
        } catch (IOException | RuntimeException _) {
            // Unreadable: as if none were saved, so the user is asked.
        }
        return passwords;
    }

    private static synchronized void save(String profileId, String password) throws IOException {
        var passwords = saved();
        var changed = (password == null) ? (passwords.remove(profileId) != null) : !password.equals(passwords.put(profileId, password));
        if (!changed) {
            return;
        }
        var members = new LinkedHashMap<String, JsonValue>();
        passwords.forEach((id, text) -> members.put(id, JsonString.of(text)));
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("passwords", JsonObject.of(members));
        var file = location();
        JsonData.write(file, JsonData.object(json));
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException _) {
            // Not a POSIX file system (Windows): the user's profile folder is private already.
        }
    }
}
