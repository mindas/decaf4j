package decaf4j.database;

import java.util.Locale;

/**
 * Whether a connection is encrypted, and how far the server's certificate is checked; each kind's driver is told in its
 * own words ({@link DatabaseKind#sslProperties}). Managed servers such as Amazon RDS take {@link #REQUIRE} at least.
 */
public enum SslMode {
    DEFAULT("Driver's default"),
    DISABLE("Off"),
    PREFER("Prefer encryption"),
    REQUIRE("Require encryption"),
    VERIFY_CA("Require, and check the certificate's authority"),
    VERIFY_FULL("Require, and check the certificate and host name");

    private final String label;

    SslMode(String label) {
        this.label = label;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static SslMode byId(String id) {
        for (var mode : values()) {
            if (mode.id().equalsIgnoreCase(id)) {
                return mode;
            }
        }
        return DEFAULT;
    }

    @Override
    public String toString() {
        return label;
    }
}
