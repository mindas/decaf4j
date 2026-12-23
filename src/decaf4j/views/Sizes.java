package decaf4j.views;

import java.util.Locale;

/**
 * Numbers of bytes and objects as the profiler shows them.
 */
final class Sizes {

    private static final String[] UNITS = {"bytes", "KB", "MB", "GB", "TB"};

    private Sizes() {
    }

    /**
     * Bytes in the largest unit that leaves a whole number, as {@code 12.3 MB}.
     */
    static String bytes(long bytes) {
        var size = (double) bytes;
        var unit = 0;
        while ((Math.abs(size) >= 1024) && (unit < UNITS.length - 1)) {
            size /= 1024;
            unit++;
        }
        return (unit == 0) ? bytes + " bytes" : String.format(Locale.ROOT, "%.1f %s", size, UNITS[unit]);
    }

    static String count(long count) {
        return String.format(Locale.ROOT, "%,d", count);
    }

    /**
     * A change, with its sign.
     */
    static String change(long change, String text) {
        return ((change > 0) ? "+" : "") + text;
    }

    static String percent(double part, double whole) {
        return (whole <= 0) ? "" : String.format(Locale.ROOT, "%.1f %%", 100 * part / whole);
    }
}
