package decaf4j.terminal;

import java.util.ArrayList;

/**
 * A terminal's history (its scrollback and its main screen) written out as text with the control sequences that draw
 * it again, colours and attributes included, so that a terminal fed it shows the same lines: what a terminal restored
 * after decaf4j starts again shows above its new program's output.
 *
 * <p>The alternate screen a full-screen program draws on is left out, as it is gone once the program ends. Blank rows
 * at the end of the screen and blanks at the end of each line are left out too. A line that was wrapped onto the next
 * because it was full is written without a line break, so it wraps again, to the width of the terminal it is fed to.
 * Hyperlinks are not kept.
 */
public final class History {

    private static final String RESET = "\u001b[0m";

    private History() {
    }

    /**
     * The history of {@code terminal}, at most its last {@code maxLines} lines.
     */
    public static String of(Terminal terminal, int maxLines) {
        var lines = new ArrayList<Line>();
        for (var i = 0; i < terminal.scrollbackSize(); i++) {
            lines.add(terminal.scrollbackLine(i));
        }
        var last = -1;
        for (var row = 0; row < terminal.rows(); row++) {
            if (end(terminal.mainLine(row)) > 0) {
                last = row;
            }
        }
        for (var row = 0; row <= last; row++) {
            lines.add(terminal.mainLine(row));
        }
        var from = Math.max(0, lines.size() - maxLines);
        var text = new StringBuilder();
        for (var i = from; i < lines.size(); i++) {
            var line = lines.get(i);
            var joined = line.isWrapped() && (i + 1 < lines.size());
            write(text, line, joined ? line.length() : end(line));
            if (!joined) {
                text.append("\r\n");
            }
        }
        return text.toString();
    }

    private static void write(StringBuilder text, Line line, int end) {
        var style = Style.DEFAULT;
        for (var column = 0; column < end; column++) {
            if (line.code(column) == Line.WIDE_TAIL) {
                continue;
            }
            var cell = line.style(column);
            if (cell != style) {
                text.append(sgr(cell));
                style = cell;
            }
            text.append(line.text(column));
        }
        if (style != Style.DEFAULT) {
            text.append(RESET);
        }
    }

    /**
     * Where a line's content ends: after its last cell that is not blank in the default look.
     */
    private static int end(Line line) {
        for (var column = line.length() - 1; column >= 0; column--) {
            if ((line.code(column) != Line.BLANK) || (line.style(column) != Style.DEFAULT)) {
                return column + 1;
            }
        }
        return 0;
    }

    /**
     * The select graphic rendition sequence that sets {@code style} from nothing.
     */
    static String sgr(long style) {
        var codes = new StringBuilder("\u001b[0");
        var flags = new int[] {Style.BOLD, Style.FAINT, Style.ITALIC, Style.BLINK, Style.INVERSE, Style.INVISIBLE, Style.STRIKE};
        var numbers = new String[] {"1", "2", "3", "5", "7", "8", "9"};
        for (var i = 0; i < flags.length; i++) {
            if (Style.has(style, flags[i])) {
                codes.append(';').append(numbers[i]);
            }
        }
        if (Style.has(style, Style.CURLY_UNDERLINE)) {
            codes.append(";4:3");
        } else if (Style.has(style, Style.DOUBLE_UNDERLINE)) {
            codes.append(";21");
        } else if (Style.has(style, Style.UNDERLINE)) {
            codes.append(";4");
        }
        if (Style.has(style, Style.OVERLINE)) {
            codes.append(";53");
        }
        color(codes, Style.foreground(style), 30, 90, 38);
        color(codes, Style.background(style), 40, 100, 48);
        return codes.append('m').toString();
    }

    private static void color(StringBuilder codes, int color, int base, int bright, int extended) {
        if (Style.isIndexed(color)) {
            var index = Style.value(color);
            if (index < 8) {
                codes.append(';').append(base + index);
            } else if (index < 16) {
                codes.append(';').append(bright + index - 8);
            } else {
                codes.append(';').append(extended).append(";5;").append(index);
            }
        } else if (Style.isRgb(color)) {
            var rgb = Style.value(color);
            codes.append(';').append(extended).append(";2;")
                .append((rgb >> 16) & 0xFF).append(';')
                .append((rgb >> 8) & 0xFF).append(';')
                .append(rgb & 0xFF);
        }
    }
}
