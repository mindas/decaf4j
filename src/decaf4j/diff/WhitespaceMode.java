package decaf4j.diff;

/**
 * How whitespace counts when lines are compared.
 */
public enum WhitespaceMode {

    /**
     * Lines must match exactly.
     */
    EXACT("Compare whitespace"),

    /**
     * Whitespace at the end of a line is ignored.
     */
    IGNORE_TRAILING("Ignore trailing whitespace"),

    /**
     * All whitespace is ignored, so re-indented or re-spaced lines match.
     */
    IGNORE_ALL("Ignore all whitespace");

    private final String label;

    WhitespaceMode(String label) {
        this.label = label;
    }

    @Override
    public String toString() {
        return label;
    }

    /**
     * The form of a line that is compared under this mode.
     */
    String normalize(String line) {
        return switch (this) {
            case EXACT -> line;
            case IGNORE_TRAILING -> line.stripTrailing();
            case IGNORE_ALL -> withoutWhitespace(line);
        };
    }

    /**
     * Tells whether a character of a line is compared under this mode, given whether only whitespace follows it.
     */
    boolean counts(char c, boolean onlyWhitespaceAfter) {
        if (!Character.isWhitespace(c)) {
            return true;
        }
        return switch (this) {
            case EXACT -> true;
            case IGNORE_TRAILING -> !onlyWhitespaceAfter;
            case IGNORE_ALL -> false;
        };
    }

    private static String withoutWhitespace(String line) {
        var kept = new StringBuilder(line.length());
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            if (!Character.isWhitespace(c)) {
                kept.append(c);
            }
        }
        return kept.toString();
    }
}
