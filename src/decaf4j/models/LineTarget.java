package decaf4j.models;

/**
 * What Go to Line reads: a line number, or a line and column as {@code 12:5} (a comma or space also separates them),
 * both counted from 1. A line past the end is taken as the last line, a column past the end of its line as the end.
 */
public final class LineTarget {

    private LineTarget() {
    }

    /**
     * The position typed, counted from 0, in a document of {@code lineCount} lines; null when it is not a line number.
     */
    public static Pos parse(String text, int lineCount) {
        var parts = text.strip().split("\\s*[:, ]\\s*", -1);
        if ((parts.length < 1) || (parts.length > 2)) {
            return null;
        }
        var line = number(parts[0]);
        var column = (parts.length == 2) ? number(parts[1]) : 1;
        if ((line < 1) || (column < 1)) {
            return null;
        }
        return new Pos(Math.min(line, lineCount) - 1, column - 1);
    }

    /**
     * The number written, or -1 when it is not one.
     */
    private static int number(String text) {
        if (text.isEmpty() || (text.length() > 9) || !text.chars().allMatch(Character::isDigit)) {
            return -1;
        }
        return Integer.parseInt(text);
    }
}
