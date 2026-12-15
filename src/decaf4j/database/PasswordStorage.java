package decaf4j.database;

import java.util.Locale;

/**
 * What decaf4j does with a profile's password: nothing to ask for, asked for at each connection, kept in memory once
 * typed until decaf4j ends, or saved in the user's config folder ({@link Passwords}), never in the project.
 */
public enum PasswordStorage {
    NONE("No password"),
    ASK("Ask each time"),
    SESSION("Ask once, until decaf4j closes"),
    SAVED("Save it");

    private final String label;

    PasswordStorage(String label) {
        this.label = label;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static PasswordStorage byId(String id) {
        for (var storage : values()) {
            if (storage.id().equalsIgnoreCase(id)) {
                return storage;
            }
        }
        return ASK;
    }

    @Override
    public String toString() {
        return label;
    }
}
