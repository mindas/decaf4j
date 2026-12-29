package decaf4j.analysis;

import decaf4j.analysis.JavaRanges.Container;
import decaf4j.analysis.JavaRanges.Kind;
import decaf4j.analysis.JavaRanges.Part;
import java.util.ArrayList;
import java.util.List;

/**
 * Move Statement Up and Down (Ctrl+Shift+Up and Down), as IntelliJ IDEA's: moves the statements or class members the lines
 * given are of, whole. A member changes places with the one beside it, comments and annotations going with each. A
 * statement moves past the one beside it, into a block that starts or ends there, and out of the one it is in, taking that
 * place's indentation; it stays in its method.
 */
public final class StatementMover {

    /**
     * What moving gives: {@code text} in place of the lines from {@code first} to {@code last}, where the lines moved are
     * now {@code by} lines further down, and {@code columns} characters further right.
     */
    public value record Move(int first, int last, String text, int by, int columns) {
    }

    /**
     * Lines, from the first to the last of them.
     */
    private value record Lines(int first, int last) {
    }

    /**
     * What a statement goes past, and the indentation it gets there; null for what it has.
     */
    private value record Past(Lines lines, String indent) {
    }

    private final List<String> lines;
    private final JavaRanges ranges;
    private final int first;
    private final int last;

    private StatementMover(List<String> lines, JavaRanges ranges, int first, int last) {
        this.lines = lines;
        this.ranges = ranges;
        this.first = first;
        this.last = last;
    }

    /**
     * Moves what the lines from {@code first} to {@code last} are of up or down; null when there is nowhere to go. Lines
     * that are of no statement or member, such as comments and enum constants, move past one line.
     */
    public static Move move(List<String> lines, JavaRanges ranges, int first, int last, boolean down) {
        return new StatementMover(lines, ranges, first, last).move(down);
    }

    private Move move(boolean down) {
        var container = container();
        var moved = (container == null) ? null : moved(container);
        if (moved == null) {
            return line(container, down);
        }
        var isMember = container.parts().stream().anyMatch(part -> (part.kind() == Kind.MEMBER) && within(part, moved));
        if (isMember) {
            var other = sibling(container, moved, down);
            return (other == null) ? null : swap(moved, other, down, null);
        }
        var past = down ? below(container, moved) : above(container, moved);
        return (past == null) ? null : swap(moved, past.lines(), down, past.indent());
    }

    /**
     * Moves the lines given past one, as they are: comments, and an enum's constants that have a line each.
     */
    private Move line(Container container, boolean down) {
        var neighbour = down ? last + 1 : first - 1;
        if ((neighbour < 0) || (neighbour >= lines.size()) || edges(container, neighbour)) {
            return null;
        }
        var from = Math.min(first, neighbour);
        var to = Math.max(last, neighbour);
        var ends = new ArrayList<Integer>();
        for (var part : (container == null) ? List.<Part>of() : container.parts()) {
            if ((firstLine(container, part) > to) || (part.end().line() < from)) {
                continue;
            }
            if ((part.kind() != Kind.CONSTANT) || (firstLine(container, part) != part.end().line())) {
                return null;
            }
            ends.add(part.end().line());
        }
        if (isInComment(from, to)) {
            return null;
        }
        var move = swap(new Lines(first, last), new Lines(neighbour, neighbour), down, null);
        var bottom = lines.get(to).stripTrailing();
        if (!ends.contains(to) || bottom.endsWith(",")) {
            return move;
        }
        // The last constant ends in a semicolon, or nothing, which stays with the last place.
        var mark = bottom.endsWith(";") ? ";" : "";
        if (ends.size() != to - from + 1) {
            return null;
        }
        var made = new ArrayList<>(List.of(move.text().split("\n", -1)));
        for (var i = 0; i < made.size(); i++) {
            var constant = made.get(i).stripTrailing().replaceFirst("[,;]$", "");
            made.set(i, constant + ((i < made.size() - 1) ? "," : mark));
        }
        return new Move(move.first(), move.last(), String.join("\n", made), move.by(), move.columns());
    }

    /**
     * Whether some of the lines are of a comment of several lines.
     */
    private boolean isInComment(int from, int to) {
        for (var line = from; line <= to; line++) {
            var text = lines.get(line).strip();
            if (text.startsWith("/*") || text.startsWith("*") || text.endsWith("*/")) {
                return true;
            }
        }
        return false;
    }

    private static boolean edges(Container container, int line) {
        return (container != null) && container.edge() && ((line == container.start().line()) || (line == container.end().line()));
    }

    /**
     * The innermost braces around the lines, those they are on the lines of not counted.
     */
    private Container container() {
        Container found = null;
        for (var container : ranges.containers()) {
            var start = container.start();
            var isCase = (start.line() >= 0) && !lines.get(start.line()).startsWith("{", start.column());
            var after = start.line() < first;
            var before = isCase ? (last <= container.end().line()) : (last < container.end().line());
            if (after && before && ((found == null) || found.start().isBefore(container.start()))) {
                found = container;
            }
        }
        return found;
    }

    /**
     * The whole lines of the parts of a container the lines given touch, with the comments above; null when they are of
     * none, or a part shares its lines with another.
     */
    private Lines moved(Container container) {
        var touched = container.parts().stream()
            .filter(part -> (firstLine(container, part) <= last) && (part.end().line() >= first))
            .toList();
        if (touched.isEmpty() || touched.stream().anyMatch(part -> part.kind() == Kind.CONSTANT)) {
            return null;
        }
        var from = Math.min(first, firstLine(container, touched.getFirst()));
        var to = Math.max(last, touched.getLast().end().line());
        for (var part : container.parts()) {
            var apart = (part.end().line() < from) || (part.start().line() > to);
            if (!apart && !touched.contains(part)) {
                return null;
            }
        }
        return new Lines(from, to);
    }

    private static boolean within(Part part, Lines lines) {
        return (part.start().line() >= lines.first()) && (part.end().line() <= lines.last());
    }

    /**
     * The first line of a part: that of the comments right above it.
     */
    private int firstLine(Container container, Part part) {
        var at = part.start().line();
        while (at - 1 > container.start().line()) {
            var line = lines.get(at - 1).strip();
            var isComment = line.startsWith("//") || line.startsWith("*") || line.startsWith("/*") || line.endsWith("*/");
            var above = at - 1;
            if (!isComment || container.parts().stream().anyMatch(other -> other.end().line() == above)) {
                break;
            }
            at--;
        }
        return at;
    }

    private Lines sibling(Container container, Lines moved, boolean down) {
        Lines found = null;
        for (var part : container.parts()) {
            var lines = new Lines(firstLine(container, part), part.end().line());
            if (part.kind() == Kind.CONSTANT) {
                continue;
            }
            if (down && (found == null) && (lines.first() > moved.last())) {
                return lines;
            }
            if (!down && (lines.last() < moved.first())) {
                found = lines;
            }
        }
        return found;
    }

    /**
     * What a statement moving down goes past: the next one whole, the lines that open its block, one line of a comment or a
     * blank one, or the brace that closes the block it is in; null at the end of its method.
     */
    private Past below(Container container, Lines moved) {
        var next = moved.last() + 1;
        if (next >= lines.size()) {
            return null;
        }
        for (var part : container.parts()) {
            if (part.start().line() == next) {
                for (var line = next; line <= part.end().line(); line++) {
                    if (opens(line)) {
                        return new Past(new Lines(next, line), indent(lines.get(next)) + unit());
                    }
                }
                return new Past(new Lines(next, part.end().line()), null);
            }
        }
        var one = new Lines(next, next);
        if (next != container.end().line()) {
            return new Past(one, null);
        }
        if (container.edge()) {
            return null;
        }
        return new Past(one, indent(lines.get(next)) + (opens(next) ? unit() : ""));
    }

    private Past above(Container container, Lines moved) {
        var next = moved.first() - 1;
        if (next < 0) {
            return null;
        }
        var one = new Lines(next, next);
        for (var part : container.parts()) {
            if (part.end().line() == next) {
                if (closes(next)) {
                    return new Past(one, indent(lines.get(next)) + unit());
                }
                return new Past(new Lines(part.start().line(), next), null);
            }
        }
        if (next != container.start().line()) {
            return new Past(one, null);
        }
        if (container.edge()) {
            return null;
        }
        if (!lines.get(next).startsWith("{", container.start().column())) {
            // The label of a case: into the case before, unless it is the first.
            var isFirst = (next == 0) || lines.get(next - 1).stripTrailing().endsWith("{");
            return isFirst ? null : new Past(one, null);
        }
        if (closes(next)) {
            return new Past(one, indent(lines.get(next)) + unit());
        }
        // Out of the block: past all of what opens it, which may take several lines.
        var from = opening(container);
        return new Past(new Lines(from, next), indent(lines.get(from)));
    }

    /**
     * The first line of the statement a block is of: of the nearest that starts before it with no other block between.
     */
    private int opening(Container block) {
        var line = block.start().line();
        var found = line;
        for (var container : ranges.containers()) {
            for (var part : container.parts()) {
                var holds = !block.start().isBefore(part.start()) && (block.end().compareTo(part.end()) <= 0);
                if (!holds || (part.kind() != Kind.STATEMENT) || (part.start().line() >= found)) {
                    continue;
                }
                var isNearest = true;
                for (var at = part.start().line(); at < line; at++) {
                    isNearest &= !opens(at);
                }
                found = isNearest ? part.start().line() : found;
            }
        }
        return found;
    }

    /**
     * Whether a line ends in the brace of a block a statement may be moved into.
     */
    private boolean opens(int line) {
        var text = lines.get(line).stripTrailing();
        return text.endsWith("{") &&
            ranges.containers().stream()
                .filter(container -> !container.edge() && (container.start().line() == line))
                .anyMatch(container -> container.start().column() == text.length() - 1);
    }

    /**
     * Whether a line starts with the brace that closes such a block.
     */
    private boolean closes(int line) {
        var text = lines.get(line);
        var column = indent(text).length();
        return text.startsWith("}", column) &&
            ranges.containers().stream()
                .filter(container -> !container.edge() && (container.end().line() == line))
                .anyMatch(container -> container.end().column() == column + 1);
    }

    private String unit() {
        return Snippets.indentUnit(String.join("\n", lines));
    }

    private static String indent(String line) {
        return line.substring(0, line.length() - line.stripLeading().length());
    }

    /**
     * The lines moved and those they change places with, what is between them staying between them.
     */
    private Move swap(Lines moved, Lines other, boolean down, String indent) {
        var from = Math.min(moved.first(), other.first());
        var to = Math.max(moved.last(), other.last());
        var own = new ArrayList<>(lines.subList(moved.first(), moved.last() + 1));
        var columns = 0;
        if (indent != null) {
            var had = own.stream().filter(line -> !line.isBlank()).findFirst().map(StatementMover::indent).orElse("");
            columns = indent.length() - had.length();
            own.replaceAll(line -> line.startsWith(had) ? indent + line.substring(had.length()) : line);
        }
        var between = down ? lines.subList(moved.last() + 1, other.first()) : lines.subList(other.last() + 1, moved.first());
        var others = lines.subList(other.first(), other.last() + 1);
        var result = new ArrayList<String>();
        result.addAll(down ? others : own);
        result.addAll(between);
        result.addAll(down ? own : others);
        var by = (others.size() + between.size()) * (down ? 1 : -1);
        return new Move(from, to, String.join("\n", result), by, columns);
    }
}
