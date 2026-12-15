package decaf4j.views;

import decaf4j.views.ColorScheme.Key;
import java.awt.Color;

/**
 * Colours of a change in a diff or merge, by what happened to the lines, from the colour scheme in use.
 */
enum DiffStyle {

    INSERTED(Key.INSERTED, Key.INSERTED_STRONG),
    DELETED(Key.DELETED, Key.DELETED_STRONG),
    MODIFIED(Key.MODIFIED, Key.MODIFIED_STRONG),
    CONFLICT(Key.CONFLICT, Key.CONFLICT_STRONG);

    private static final double FADE = 0.45;

    private final Key background;
    private final Key strong;

    DiffStyle(Key background, Key strong) {
        this.background = background;
        this.strong = strong;
    }

    /**
     * The style of a change that replaced {@code fromLength} lines with {@code toLength} lines.
     */
    static DiffStyle of(int fromLength, int toLength) {
        if (fromLength == 0) {
            return INSERTED;
        }
        if (toLength == 0) {
            return DELETED;
        }
        return MODIFIED;
    }

    /**
     * Behind changed lines.
     */
    Color background() {
        return Theme.color(background);
    }

    /**
     * Behind changed characters, and for edges and markers.
     */
    Color strong() {
        return Theme.color(strong);
    }

    /**
     * Behind lines of a change that is dealt with: applied or ignored.
     */
    Color faded() {
        return ColorScheme.mix(background(), Theme.color(Key.BACKGROUND), FADE);
    }

    /**
     * Behind changed characters of a change that is dealt with.
     */
    Color fadedStrong() {
        return ColorScheme.mix(strong(), Theme.color(Key.BACKGROUND), FADE);
    }
}
