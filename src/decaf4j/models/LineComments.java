package decaf4j.models;

import java.util.ArrayList;
import java.util.List;

/**
 * Toggling line comments on a run of lines, as Ctrl+/ does. When every line that is not blank starts with the comment
 * marker (after its indentation), the markers are taken off, with one space after each; otherwise each such line gets
 * the marker and a space, put at the smallest indentation among them, so the lines keep lining up. Blank lines are left
 * as they are, unless all are blank, when each gets the marker at its end.
 */
public final class LineComments {

    /**
     * The lines after toggling, whether they were commented ({@code false}: uncommented), and for each line how its text
     * moved, to keep the caret and selection on the same characters.
     */
    public value record Toggled(List<String> lines, boolean commented, List<Shift> shifts) {

        /**
         * Where a column of line {@code index} is after toggling.
         */
        public int column(int index, int column) {
            return shifts.get(index).moved(column);
        }
    }

    /**
     * Text at {@code column} and after moved by {@code by} characters: right when a marker was put in, left when one
     * was taken off; a column inside the text taken off lands where it was.
     */
    public value record Shift(int column, int by) {

        int moved(int at) {
            if (by >= 0) {
                return (at < column) ? at : at + by;
            }
            if (at <= column) {
                return at;
            }
            return Math.max(column, at + by);
        }
    }

    private LineComments() {
    }

    public static Toggled toggle(List<String> lines, String marker) {
        var indents = new ArrayList<Integer>();
        var allCommented = true;
        var anyCode = false;
        var smallest = Integer.MAX_VALUE;
        for (var line : lines) {
            var indent = indentation(line);
            indents.add(indent);
            if (indent == line.length()) {
                continue;
            }
            anyCode = true;
            smallest = Math.min(smallest, indent);
            allCommented = allCommented && line.startsWith(marker, indent);
        }
        var result = new ArrayList<String>();
        var shifts = new ArrayList<Shift>();
        if (!anyCode) {
            for (var line : lines) {
                result.add(line + marker);
                shifts.add(new Shift(line.length(), marker.length()));
            }
            return new Toggled(result, true, shifts);
        }
        for (var i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            var indent = indents.get(i);
            if (indent == line.length()) {
                result.add(line);
                shifts.add(new Shift(0, 0));
            } else if (allCommented) {
                var end = indent + marker.length();
                if ((end < line.length()) && (line.charAt(end) == ' ')) {
                    end++;
                }
                result.add(line.substring(0, indent) + line.substring(end));
                shifts.add(new Shift(indent, indent - end));
            } else {
                result.add(line.substring(0, smallest) + marker + " " + line.substring(smallest));
                shifts.add(new Shift(smallest, marker.length() + 1));
            }
        }
        return new Toggled(result, !allCommented, shifts);
    }

    private static int indentation(String line) {
        var i = 0;
        while ((i < line.length()) && ((line.charAt(i) == ' ') || (line.charAt(i) == '\t'))) {
            i++;
        }
        return i;
    }
}
