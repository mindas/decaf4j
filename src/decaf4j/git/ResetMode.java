package decaf4j.git;

import java.util.Locale;

/**
 * What {@code git reset} keeps when it moves the current branch: soft keeps the index and files, mixed keeps the
 * files, hard keeps nothing.
 */
public enum ResetMode {
    SOFT,
    MIXED,
    HARD;

    public String option() {
        return "--" + name().toLowerCase(Locale.ROOT);
    }
}
