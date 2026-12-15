package decaf4j.diff;

import java.util.List;

/**
 * Which change Next Difference (F7) and Previous Difference (Shift+F7) go to, as IntelliJ IDEA's diff and merge windows
 * choose it: from the line the caret is on, in the side it is in, wherever the caret is; going to a change puts the
 * caret at its start, so stepping on goes from there. The next change is the first that starts after the caret's line;
 * the previous one is the last that ends at or before it, so from inside a change it is the one before. A change is a
 * range of lines in the caret's side, {@code end} not included; a change that only removes lines from that side is
 * empty there, {@code start} equal to {@code end}.
 */
public final class ChangeSteps {

    /**
     * A change's lines in one side.
     */
    public value record Range(int start, int end) {
    }

    private ChangeSteps() {
    }

    /**
     * The index of the change F7 goes to from {@code caretLine}, or -1 when no change starts after it.
     */
    public static int next(List<Range> changes, int caretLine) {
        for (var i = 0; i < changes.size(); i++) {
            if (changes.get(i).start() > caretLine) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The index of the change Shift+F7 goes to from {@code caretLine}, or -1 when the caret is in the first change or
     * before it.
     */
    public static int previous(List<Range> changes, int caretLine) {
        if (changes.isEmpty() || (caretLine == 0)) {
            return -1;
        }
        var first = changes.getFirst();
        if ((first.end() > caretLine) || (first.start() >= caretLine)) {
            return -1;
        }
        for (var i = 0; i < changes.size() - 1; i++) {
            var next = changes.get(i + 1);
            if ((next.end() > caretLine) || (next.start() >= caretLine)) {
                return i;
            }
        }
        return changes.size() - 1;
    }
}
