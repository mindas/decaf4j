package decaf4j.diff;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Numbers distinct lines, so that sequences of lines can be compared as arrays of ints. Lines are numbered after the
 * whitespace mode has normalized them, so lines that only differ in ignored whitespace get the same number. Use one
 * instance for all the texts being compared.
 */
final class LineIds {

    private final Map<String, Integer> ids = new HashMap<>();
    private final WhitespaceMode mode;

    LineIds(WhitespaceMode mode) {
        this.mode = mode;
    }

    int[] of(List<String> lines) {
        var result = new int[lines.size()];
        for (var i = 0; i < result.length; i++) {
            result[i] = idOf(mode.normalize(lines.get(i)));
        }
        return result;
    }

    /**
     * The number of a blank line.
     */
    int blank() {
        return idOf(mode.normalize(""));
    }

    private int idOf(String normalized) {
        var id = ids.get(normalized);
        if (id == null) {
            id = ids.size();
            ids.put(normalized, id);
        }
        return id;
    }
}
