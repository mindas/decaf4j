package decaf4j.terminal;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A terminal emulator, as xterm and the terminals that follow it behave for the programs that run in them (shells,
 * editors, pagers, coding agents): it takes what a program writes ({@link #feed}) and keeps the screen it makes, a
 * grid of {@link Line}s with the cursor, the lines scrolled off the top of it (the scrollback), and the alternate
 * screen full-screen programs draw on; and it answers the program's questions about the terminal through
 * {@code reply}, as a terminal writes its answers to the program's input.
 *
 * <p>It understands what such programs use: moving the cursor, erasing, inserting and deleting characters and lines,
 * scrolling regions, colours (16, 256 and direct RGB) and the other text attributes, the alternate screen, bracketed
 * paste, mouse reporting, focus events, synchronized output, DEC line-drawing characters, wide characters and combining
 * marks, the window title and the working directory (OSC 0, 2, 7), hyperlinks (OSC 8), notifications (OSC 9, 777) and
 * the status a program reports of itself (OSC 7501, as herdr's Program Status Protocol). It is a model only: drawing
 * it, and the keys and mouse ({@link Keys}), are left to its user.
 *
 * <p>Not thread-safe: one thread feeds it, reads it and resizes it (the event thread, in decaf4j). Not a value class:
 * it is the state of one terminal, which changes as the program writes.
 */
public final class Terminal {

    /**
     * What a terminal tells its user besides its screen. Every method has a default that does nothing.
     */
    public interface Listener {

        default void titleChanged(String title) {
        }

        default void bell() {
        }

        /**
         * A desktop notification the program asks for (OSC 9 or OSC 777).
         */
        default void notification(String title, String body) {
        }

        /**
         * The status the program reports of itself (OSC 7501), as its fields.
         */
        default void statusChanged(Map<String, String> status) {
        }
    }

    /**
     * Which mouse events the program asked to be told of.
     */
    public enum MouseTracking {
        NONE,
        /**
         * Presses only (mode 9).
         */
        PRESS,
        /**
         * Presses and releases, and the wheel (mode 1000).
         */
        CLICKS,
        /**
         * Also moves while a button is down (mode 1002).
         */
        DRAGS,
        /**
         * Every move (mode 1003).
         */
        MOVES
    }

    public enum CursorShape {
        BLOCK,
        UNDERLINE,
        BAR
    }

    /**
     * Where the cursor was saved by {@code ESC 7} (DECSC), with what goes with it.
     */
    private value record SavedCursor(int x, int y, long style, boolean pendingWrap, boolean originMode, int g0, int g1, int shift) {
    }

    private static final int CHARSET_ASCII = 0;
    private static final int CHARSET_GRAPHICS = 1;

    /**
     * The DEC special graphics characters, for {@code _} to {@code ~} (0x5F–0x7E), as Unicode.
     */
    private static final String GRAPHICS = " ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·";

    private static final int MAX_HYPERLINKS = 10_000;

    private final Consumer<byte[]> reply;
    private final Parser parser;
    private Listener listener = new Listener() { };

    private int columns;
    private int rows;
    private Line[] main;
    private Line[] alternate;
    private Line[] screen;
    private final Scrollback scrollback;
    private long dropped;

    private int x;
    private int y;
    private boolean pendingWrap;
    private long style = Style.DEFAULT;
    private int link;
    private int top;
    private int bottom;
    private boolean[] tabStops;
    private SavedCursor savedMain;
    private SavedCursor savedAlternate;
    private int g0 = CHARSET_ASCII;
    private int g1 = CHARSET_ASCII;
    private int shift;
    private int lastPrinted = -1;

    private boolean insertMode;
    private boolean newLineMode;
    private boolean applicationCursorKeys;
    private boolean applicationKeypad;
    private boolean originMode;
    private boolean autoWrap = true;
    private boolean cursorVisible = true;
    private boolean reverseVideo;
    private boolean bracketedPaste;
    private boolean focusEvents;
    private boolean synchronizedOutput;
    private boolean alternateScroll = true;
    private boolean sgrMouse;
    private MouseTracking mouseTracking = MouseTracking.NONE;
    private CursorShape cursorShape = CursorShape.BLOCK;

    private String title = "";
    private final ArrayDeque<String> titles = new ArrayDeque<>();
    private String workingDirectory;
    private Map<String, String> status = Map.of();
    private final List<String> hyperlinks = new ArrayList<>(List.of(""));
    private final Map<String, Integer> hyperlinkIds = new HashMap<>();

    private int foregroundRgb = 0xBFBFBF;
    private int backgroundRgb;
    private int[] ansiRgb = new int[16];
    private int cellWidth = 8;
    private int cellHeight = 16;
    private long changes;

    /**
     * A terminal of {@code columns} by {@code rows} cells that keeps up to {@code scrollbackLimit} lines scrolled off
     * the top, and writes its answers to the program to {@code reply}.
     */
    public Terminal(int columns, int rows, int scrollbackLimit, Consumer<byte[]> reply) {
        this.columns = Math.max(1, columns);
        this.rows = Math.max(1, rows);
        this.reply = reply;
        scrollback = new Scrollback(Math.max(0, scrollbackLimit));
        main = blankScreen();
        alternate = blankScreen();
        screen = main;
        top = 0;
        bottom = this.rows - 1;
        tabStops = defaultTabStops(this.columns);
        parser = new Parser(new Handler());
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /**
     * Takes what the program wrote.
     */
    public void feed(byte[] bytes, int offset, int length) {
        parser.feed(bytes, offset, length);
        changes++;
    }

    public void feed(String text) {
        var bytes = text.getBytes(StandardCharsets.UTF_8);
        feed(bytes, 0, bytes.length);
    }

    /**
     * The colours the terminal says it has when a program asks (OSC 4, 10, 11): its text, its background and the 16
     * colours of its palette, as RGB.
     */
    public void setColors(int foreground, int background, int[] ansi) {
        foregroundRgb = foreground;
        backgroundRgb = background;
        ansiRgb = ansi.clone();
    }

    /**
     * The size of a cell in pixels, for a program that asks (CSI 14 t and 16 t).
     */
    public void setCellSize(int width, int height) {
        cellWidth = width;
        cellHeight = height;
    }

    /**
     * A counter that goes up whenever the screen may have changed, so a view can tell whether to draw it again.
     */
    public long changes() {
        return changes;
    }

    public int columns() {
        return columns;
    }

    public int rows() {
        return rows;
    }

    /**
     * Row {@code row} of the screen shown, the alternate one when a program drew on it.
     */
    public Line line(int row) {
        return screen[row];
    }

    /**
     * Row {@code row} of the main screen, even while a program draws on the alternate one.
     */
    public Line mainLine(int row) {
        return main[row];
    }

    /**
     * How many lines have scrolled off the top of the main screen and are kept.
     */
    public int scrollbackSize() {
        return scrollback.size();
    }

    /**
     * Line {@code index} of the scrollback, 0 being the oldest kept.
     */
    public Line scrollbackLine(int index) {
        return scrollback.get(index);
    }

    /**
     * How many lines have been dropped off the top of the scrollback since the terminal started, so a place given as
     * {@code dropped + index} stays the same line while more scroll off.
     */
    public long linesDropped() {
        return dropped;
    }

    public int cursorColumn() {
        return x;
    }

    public int cursorRow() {
        return y;
    }

    public boolean cursorVisible() {
        return cursorVisible;
    }

    public CursorShape cursorShape() {
        return cursorShape;
    }

    public boolean isAlternateScreen() {
        return screen == alternate;
    }

    public boolean applicationCursorKeys() {
        return applicationCursorKeys;
    }

    public boolean applicationKeypad() {
        return applicationKeypad;
    }

    public boolean newLineMode() {
        return newLineMode;
    }

    public boolean bracketedPaste() {
        return bracketedPaste;
    }

    public boolean focusEvents() {
        return focusEvents;
    }

    /**
     * Whether the program is in the middle of drawing a frame (mode 2026), so the screen should not be drawn yet.
     */
    public boolean synchronizedOutput() {
        return synchronizedOutput;
    }

    /**
     * Whether the wheel, on the alternate screen without mouse reporting, should send the arrow keys (mode 1007).
     */
    public boolean alternateScroll() {
        return alternateScroll;
    }

    public boolean reverseVideo() {
        return reverseVideo;
    }

    public MouseTracking mouseTracking() {
        return mouseTracking;
    }

    public boolean sgrMouse() {
        return sgrMouse;
    }

    public String title() {
        return title;
    }

    /**
     * The folder the shell says it is in (OSC 7), or null when it has not said.
     */
    public String workingDirectory() {
        return workingDirectory;
    }

    /**
     * The status the program last reported of itself (OSC 7501).
     */
    public Map<String, String> status() {
        return status;
    }

    /**
     * The address of hyperlink {@code id}, as {@link Line#link} gives it.
     */
    public String hyperlink(int id) {
        return ((id > 0) && (id < hyperlinks.size())) ? hyperlinks.get(id) : null;
    }

    /**
     * Makes the terminal {@code columns} by {@code rows}. Lines are cut or padded, not wrapped again; when the screen
     * gets shorter, lines above the cursor go to the scrollback, and when it gets taller they come back from it.
     */
    public void resize(int newColumns, int newRows) {
        newColumns = Math.max(1, newColumns);
        newRows = Math.max(1, newRows);
        if ((newColumns == columns) && (newRows == rows)) {
            return;
        }
        var fill = Style.erased(style);
        for (var line : main) {
            line.resize(newColumns, fill);
        }
        for (var line : alternate) {
            line.resize(newColumns, fill);
        }
        var onMain = screen == main;
        main = resizeMain(newColumns, newRows, onMain);
        alternate = resizeAlternate(newColumns, newRows);
        screen = onMain ? main : alternate;
        columns = newColumns;
        rows = newRows;
        var oldStops = tabStops.length;
        tabStops = Arrays.copyOf(tabStops, columns);
        for (var column = oldStops; column < columns; column++) {
            tabStops[column] = column % 8 == 0;
        }
        top = 0;
        bottom = rows - 1;
        x = Math.min(x, columns - 1);
        y = Math.clamp(y, 0, rows - 1);
        pendingWrap = false;
        changes++;
    }

    private Line[] resizeMain(int newColumns, int newRows, boolean cursorHere) {
        var lines = new ArrayList<Line>(Arrays.asList(main));
        var fill = Style.erased(style);
        if (newRows < rows) {
            var cursorRow = cursorHere ? y : ((savedMain != null) ? savedMain.y() : 0);
            var excess = rows - newRows;
            // Blank lines below the cursor go first, then lines above it to the scrollback.
            while ((excess > 0) && (lines.size() - 1 > cursorRow) && lines.getLast().text().isEmpty()) {
                lines.removeLast();
                excess--;
            }
            while (excess > 0) {
                push(lines.removeFirst());
                excess--;
                if (cursorHere) {
                    y--;
                }
            }
        } else {
            var added = newRows - rows;
            while ((added > 0) && !scrollback.isEmpty()) {
                var back = scrollback.removeNewest();
                back.resize(newColumns, fill);
                lines.addFirst(back);
                added--;
                if (cursorHere) {
                    y++;
                }
            }
            while (lines.size() < newRows) {
                lines.add(new Line(newColumns, fill));
            }
        }
        return lines.toArray(new Line[0]);
    }

    private Line[] resizeAlternate(int newColumns, int newRows) {
        var lines = Arrays.copyOf(alternate, newRows);
        for (var row = 0; row < newRows; row++) {
            if (lines[row] == null) {
                lines[row] = new Line(newColumns, Style.erased(style));
            }
        }
        return lines;
    }

    private Line[] blankScreen() {
        var lines = new Line[rows];
        for (var row = 0; row < rows; row++) {
            lines[row] = new Line(columns, Style.DEFAULT);
        }
        return lines;
    }

    private static boolean[] defaultTabStops(int columns) {
        var stops = new boolean[columns];
        for (var column = 0; column < columns; column += 8) {
            stops[column] = true;
        }
        return stops;
    }

    private void push(Line line) {
        if (scrollback.add(line)) {
            dropped++;
        }
    }

    /**
     * Clear Buffer: drops the scrollback and the lines above the cursor, and moves the cursor's line to the top, so a
     * shell's prompt stays where it was typed on. Nothing is done on the alternate screen, which a program redraws.
     */
    public void clearBuffer() {
        if (screen == alternate) {
            return;
        }
        dropped += scrollback.size();
        scrollback.clear();
        var kept = main[y];
        for (var row = 0; row < rows; row++) {
            main[row] = new Line(columns, Style.DEFAULT);
        }
        main[0] = kept;
        y = 0;
        changes++;
    }

    // Writing characters.

    private void print(int codePoint) {
        var charset = (shift == 0) ? g0 : g1;
        if ((charset == CHARSET_GRAPHICS) && (codePoint >= 0x5F) && (codePoint <= 0x7E)) {
            codePoint = GRAPHICS.codePointAt(GRAPHICS.offsetByCodePoints(0, codePoint - 0x5F));
        }
        var width = CharWidth.of(codePoint);
        if (width == 0) {
            var column = pendingWrap ? x : (x - 1);
            if (column >= 0) {
                screen[y].combine(column, codePoint);
            }
            return;
        }
        if (pendingWrap) {
            if (autoWrap) {
                screen[y].setWrapped(true);
                index();
                x = 0;
            }
            pendingWrap = false;
        }
        if ((width == 2) && (x == columns - 1)) {
            if (!autoWrap || (columns < 2)) {
                return;
            }
            screen[y].erase(x, columns, Style.erased(style));
            screen[y].setWrapped(true);
            index();
            x = 0;
        }
        var line = screen[y];
        var fill = Style.erased(style);
        if (insertMode) {
            line.insert(x, width, columns, fill);
        }
        line.splitWide(x, fill);
        if (width == 2) {
            line.splitWide(x + 1, fill);
        }
        line.set(x, codePoint, style, link);
        if (width == 2) {
            line.set(x + 1, Line.WIDE_TAIL, style, link);
        }
        lastPrinted = codePoint;
        x += width;
        if (x >= columns) {
            x = columns - 1;
            pendingWrap = autoWrap;
        }
    }

    // Moving and scrolling.

    /**
     * Moves down a line, scrolling the region up when the cursor is at its bottom.
     */
    private void index() {
        if (y == bottom) {
            scrollUp(1);
        } else if (y < rows - 1) {
            y++;
        }
    }

    private void reverseIndex() {
        if (y == top) {
            scrollDown(1);
        } else if (y > 0) {
            y--;
        }
    }

    /**
     * Scrolls the scrolling region up {@code count} lines, the lines off its top going to the scrollback when the region
     * starts at the top of the main screen.
     */
    private void scrollUp(int count) {
        var n = Math.min(count, bottom - top + 1);
        var fill = Style.erased(style);
        for (var i = 0; i < n; i++) {
            var gone = screen[top];
            if ((screen == main) && (top == 0)) {
                push(gone);
            }
            System.arraycopy(screen, top + 1, screen, top, bottom - top);
            screen[bottom] = new Line(columns, fill);
        }
    }

    private void scrollDown(int count) {
        var n = Math.min(count, bottom - top + 1);
        var fill = Style.erased(style);
        for (var i = 0; i < n; i++) {
            System.arraycopy(screen, top, screen, top + 1, bottom - top);
            screen[top] = new Line(columns, fill);
        }
    }

    private void moveTo(int column, int row) {
        x = Math.clamp(column, 0, columns - 1);
        if (originMode) {
            y = Math.clamp(row + top, top, bottom);
        } else {
            y = Math.clamp(row, 0, rows - 1);
        }
        pendingWrap = false;
    }

    /**
     * Moves the cursor up or down, stopping at the scrolling region's edge when it starts inside it.
     */
    private void moveVertically(int by) {
        var upper = ((y >= top) && (y <= bottom)) ? top : 0;
        var lower = ((y >= top) && (y <= bottom)) ? bottom : (rows - 1);
        y = Math.clamp(y + by, upper, lower);
        pendingWrap = false;
    }

    private void tab(int count) {
        for (var i = 0; i < count; i++) {
            var next = x + 1;
            while ((next < columns - 1) && !tabStops[next]) {
                next++;
            }
            x = Math.min(next, columns - 1);
        }
        pendingWrap = false;
    }

    private void backTab(int count) {
        for (var i = 0; i < count; i++) {
            var previous = x - 1;
            while ((previous > 0) && !tabStops[previous]) {
                previous--;
            }
            x = Math.max(previous, 0);
        }
        pendingWrap = false;
    }

    // Erasing, inserting and deleting.

    private void eraseInDisplay(int mode) {
        var fill = Style.erased(style);
        switch (mode) {
            case 0 -> {
                screen[y].erase(x, columns, fill);
                screen[y].setWrapped(false);
                for (var row = y + 1; row < rows; row++) {
                    screen[row] = new Line(columns, fill);
                }
            }
            case 1 -> {
                for (var row = 0; row < y; row++) {
                    screen[row] = new Line(columns, fill);
                }
                screen[y].erase(0, x + 1, fill);
            }
            case 2 -> {
                for (var row = 0; row < rows; row++) {
                    screen[row] = new Line(columns, fill);
                }
            }
            case 3 -> {
                dropped += scrollback.size();
                scrollback.clear();
            }
            default -> {
                // Not a mode.
            }
        }
        pendingWrap = false;
    }

    private void eraseInLine(int mode) {
        var fill = Style.erased(style);
        switch (mode) {
            case 0 -> {
                screen[y].erase(x, columns, fill);
                screen[y].setWrapped(false);
            }
            case 1 -> screen[y].erase(0, x + 1, fill);
            case 2 -> {
                screen[y].erase(0, columns, fill);
                screen[y].setWrapped(false);
            }
            default -> {
                // Not a mode.
            }
        }
        pendingWrap = false;
    }

    private void insertLines(int count) {
        if ((y < top) || (y > bottom)) {
            return;
        }
        var savedTop = top;
        top = y;
        scrollDown(count);
        top = savedTop;
        x = 0;
        pendingWrap = false;
    }

    private void deleteLines(int count) {
        if ((y < top) || (y > bottom)) {
            return;
        }
        var savedTop = top;
        top = y;
        var n = Math.min(count, bottom - top + 1);
        var fill = Style.erased(style);
        for (var i = 0; i < n; i++) {
            System.arraycopy(screen, top + 1, screen, top, bottom - top);
            screen[bottom] = new Line(columns, fill);
        }
        top = savedTop;
        x = 0;
        pendingWrap = false;
    }

    // Saving the cursor, screens and resets.

    private void saveCursor() {
        var saved = new SavedCursor(x, y, style, pendingWrap, originMode, g0, g1, shift);
        if (screen == main) {
            savedMain = saved;
        } else {
            savedAlternate = saved;
        }
    }

    private void restoreCursor() {
        var saved = (screen == main) ? savedMain : savedAlternate;
        if (saved == null) {
            x = 0;
            y = 0;
            style = Style.DEFAULT;
            originMode = false;
            pendingWrap = false;
            g0 = CHARSET_ASCII;
            g1 = CHARSET_ASCII;
            shift = 0;
            return;
        }
        x = Math.min(saved.x(), columns - 1);
        y = Math.min(saved.y(), rows - 1);
        style = saved.style();
        pendingWrap = saved.pendingWrap();
        originMode = saved.originMode();
        g0 = saved.g0();
        g1 = saved.g1();
        shift = saved.shift();
    }

    private void useAlternate(boolean on, boolean clear, boolean cursor) {
        if (on == (screen == alternate)) {
            return;
        }
        if (on) {
            if (cursor) {
                saveCursor();
            }
            screen = alternate;
            if (clear) {
                for (var row = 0; row < rows; row++) {
                    alternate[row] = new Line(columns, Style.erased(style));
                }
            }
        } else {
            if (clear) {
                for (var row = 0; row < rows; row++) {
                    alternate[row] = new Line(columns, Style.DEFAULT);
                }
            }
            screen = main;
            if (cursor) {
                restoreCursor();
            }
        }
        pendingWrap = false;
    }

    private void softReset() {
        insertMode = false;
        originMode = false;
        autoWrap = true;
        cursorVisible = true;
        applicationCursorKeys = false;
        applicationKeypad = false;
        top = 0;
        bottom = rows - 1;
        style = Style.DEFAULT;
        g0 = CHARSET_ASCII;
        g1 = CHARSET_ASCII;
        shift = 0;
        savedMain = null;
        savedAlternate = null;
        pendingWrap = false;
    }

    private void fullReset() {
        softReset();
        main = blankScreen();
        alternate = blankScreen();
        screen = main;
        x = 0;
        y = 0;
        newLineMode = false;
        reverseVideo = false;
        bracketedPaste = false;
        focusEvents = false;
        synchronizedOutput = false;
        sgrMouse = false;
        mouseTracking = MouseTracking.NONE;
        cursorShape = CursorShape.BLOCK;
        tabStops = defaultTabStops(columns);
        link = 0;
        setTitle("");
    }

    private void setTitle(String next) {
        if (!next.equals(title)) {
            title = next;
            listener.titleChanged(next);
        }
    }

    // Answers.

    private void answer(String text) {
        reply.accept(text.getBytes(StandardCharsets.UTF_8));
    }

    private void deviceStatus(int marker, int request) {
        if (request == 5) {
            answer("\u001b[0n");
        } else if (request == 6) {
            var row = originMode ? (y - top + 1) : (y + 1);
            answer("\u001b[" + ((marker == '?') ? "?" : "") + row + ";" + (x + 1) + "R");
        }
    }

    private void windowOperation(Parser.Params params) {
        switch (params.get(0, 0)) {
            case 14 -> answer("\u001b[4;" + (rows * cellHeight) + ";" + (columns * cellWidth) + "t");
            case 16 -> answer("\u001b[6;" + cellHeight + ";" + cellWidth + "t");
            case 18 -> answer("\u001b[8;" + rows + ";" + columns + "t");
            case 22 -> {
                titles.push(title);
                if (titles.size() > 10) {
                    titles.removeLast();
                }
            }
            case 23 -> {
                if (!titles.isEmpty()) {
                    setTitle(titles.pop());
                }
            }
            default -> {
                // Moving, resizing and iconifying the window are not for a program to do.
            }
        }
    }

    /**
     * Answers DECRQM: whether a mode is set (1), reset (2) or unknown (0).
     */
    private void reportMode(boolean dec, int mode) {
        var state = dec ? decModeState(mode) : ansiModeState(mode);
        answer("\u001b[" + (dec ? "?" : "") + mode + ";" + state + "$y");
    }

    private int ansiModeState(int mode) {
        return switch (mode) {
            case 4 -> insertMode ? 1 : 2;
            case 20 -> newLineMode ? 1 : 2;
            default -> 0;
        };
    }

    private int decModeState(int mode) {
        Boolean on = switch (mode) {
            case 1 -> applicationCursorKeys;
            case 5 -> reverseVideo;
            case 6 -> originMode;
            case 7 -> autoWrap;
            case 9 -> mouseTracking == MouseTracking.PRESS;
            case 12 -> false;
            case 25 -> cursorVisible;
            case 47, 1047, 1049 -> screen == alternate;
            case 1000 -> mouseTracking == MouseTracking.CLICKS;
            case 1002 -> mouseTracking == MouseTracking.DRAGS;
            case 1003 -> mouseTracking == MouseTracking.MOVES;
            case 1004 -> focusEvents;
            case 1006 -> sgrMouse;
            case 1007 -> alternateScroll;
            case 2004 -> bracketedPaste;
            case 2026 -> synchronizedOutput;
            default -> null;
        };
        if (on == null) {
            return 0;
        }
        return on ? 1 : 2;
    }

    private void setDecMode(int mode, boolean on) {
        switch (mode) {
            case 1 -> applicationCursorKeys = on;
            case 5 -> reverseVideo = on;
            case 6 -> {
                originMode = on;
                moveTo(0, 0);
            }
            case 7 -> {
                autoWrap = on;
                if (!on) {
                    pendingWrap = false;
                }
            }
            case 9 -> mouseTracking = on ? MouseTracking.PRESS : MouseTracking.NONE;
            case 25 -> cursorVisible = on;
            case 47 -> useAlternate(on, false, false);
            case 1047 -> useAlternate(on, !on, false);
            case 1048 -> {
                if (on) {
                    saveCursor();
                } else {
                    restoreCursor();
                }
            }
            case 1049 -> useAlternate(on, on, true);
            case 1000 -> mouseTracking = on ? MouseTracking.CLICKS : MouseTracking.NONE;
            case 1002 -> mouseTracking = on ? MouseTracking.DRAGS : MouseTracking.NONE;
            case 1003 -> mouseTracking = on ? MouseTracking.MOVES : MouseTracking.NONE;
            case 1004 -> focusEvents = on;
            case 1006 -> sgrMouse = on;
            case 1007 -> alternateScroll = on;
            case 2004 -> bracketedPaste = on;
            case 2026 -> synchronizedOutput = on;
            default -> {
                // Modes left alone: cursor blinking (12), column mode (3) and others no current program needs.
            }
        }
    }

    // Character attributes.

    private void selectGraphicRendition(Parser.Params params) {
        if (params.count() == 0) {
            style = Style.DEFAULT;
            return;
        }
        var i = 0;
        while (i < params.count()) {
            var code = params.get(i, 0);
            var next = i + 1;
            switch (code) {
                case 0 -> style = Style.DEFAULT;
                case 1 -> style = Style.withFlag(style, Style.BOLD, true);
                case 2 -> style = Style.withFlag(style, Style.FAINT, true);
                case 3 -> style = Style.withFlag(style, Style.ITALIC, true);
                case 4 -> {
                    var kind = params.isSub(next) ? params.get(next, 1) : 1;
                    if (params.isSub(next)) {
                        next++;
                    }
                    style = Style.withFlag(style, Style.UNDERLINE | Style.DOUBLE_UNDERLINE | Style.CURLY_UNDERLINE, false);
                    if (kind == 2) {
                        style = Style.withFlag(style, Style.DOUBLE_UNDERLINE, true);
                    } else if (kind >= 3) {
                        style = Style.withFlag(style, Style.CURLY_UNDERLINE, true);
                    } else if (kind == 1) {
                        style = Style.withFlag(style, Style.UNDERLINE, true);
                    }
                }
                case 5, 6 -> style = Style.withFlag(style, Style.BLINK, true);
                case 7 -> style = Style.withFlag(style, Style.INVERSE, true);
                case 8 -> style = Style.withFlag(style, Style.INVISIBLE, true);
                case 9 -> style = Style.withFlag(style, Style.STRIKE, true);
                case 21 -> style = Style.withFlag(style, Style.DOUBLE_UNDERLINE, true);
                case 22 -> style = Style.withFlag(style, Style.BOLD | Style.FAINT, false);
                case 23 -> style = Style.withFlag(style, Style.ITALIC, false);
                case 24 -> style = Style.withFlag(style, Style.UNDERLINE | Style.DOUBLE_UNDERLINE | Style.CURLY_UNDERLINE, false);
                case 25 -> style = Style.withFlag(style, Style.BLINK, false);
                case 27 -> style = Style.withFlag(style, Style.INVERSE, false);
                case 28 -> style = Style.withFlag(style, Style.INVISIBLE, false);
                case 29 -> style = Style.withFlag(style, Style.STRIKE, false);
                case 30, 31, 32, 33, 34, 35, 36, 37 -> style = Style.withForeground(style, Style.indexed(code - 30));
                case 38 -> {
                    var color = new int[1];
                    next = extendedColor(params, i, color);
                    if (color[0] >= 0) {
                        style = Style.withForeground(style, color[0]);
                    }
                }
                case 39 -> style = Style.withForeground(style, Style.DEFAULT_COLOR);
                case 40, 41, 42, 43, 44, 45, 46, 47 -> style = Style.withBackground(style, Style.indexed(code - 40));
                case 48 -> {
                    var color = new int[1];
                    next = extendedColor(params, i, color);
                    if (color[0] >= 0) {
                        style = Style.withBackground(style, color[0]);
                    }
                }
                case 49 -> style = Style.withBackground(style, Style.DEFAULT_COLOR);
                case 53 -> style = Style.withFlag(style, Style.OVERLINE, true);
                case 55 -> style = Style.withFlag(style, Style.OVERLINE, false);
                case 58 -> next = extendedColor(params, i, new int[1]);
                case 90, 91, 92, 93, 94, 95, 96, 97 -> style = Style.withForeground(style, Style.indexed(code - 90 + 8));
                case 100, 101, 102, 103, 104, 105, 106, 107 -> style = Style.withBackground(style, Style.indexed(code - 100 + 8));
                default -> {
                    // Other attributes (fonts, framing) are not drawn.
                }
            }
            while (params.isSub(next)) {
                next++;
            }
            i = next;
        }
    }

    /**
     * Reads the colour after {@code 38}, {@code 48} or {@code 58} at {@code at}, in either the colon form
     * ({@code 38:2::r:g:b}, {@code 38:5:n}) or the semicolon one ({@code 38;2;r;g;b}, {@code 38;5;n}), into
     * {@code color} (-1 when there is none), and returns where the next attribute starts.
     */
    private static int extendedColor(Parser.Params params, int at, int[] color) {
        color[0] = -1;
        if (params.isSub(at + 1)) {
            var kind = params.get(at + 1, 0);
            var end = at + 2;
            while (params.isSub(end)) {
                end++;
            }
            if (kind == 5) {
                color[0] = Style.indexed(params.get(at + 2, 0));
            } else if (kind == 2) {
                // The colour space may be given before r, g and b, or left out.
                var values = end - (at + 2);
                var first = (values >= 4) ? (at + 3) : (at + 2);
                color[0] = rgb(params, first);
            }
            return end;
        }
        var kind = params.get(at + 1, 0);
        if (kind == 5) {
            color[0] = Style.indexed(params.get(at + 2, 0));
            return at + 3;
        }
        if (kind == 2) {
            color[0] = rgb(params, at + 2);
            return at + 5;
        }
        return at + 2;
    }

    /**
     * A direct colour from the red, green and blue parameters from {@code at}, each clamped to 0–255.
     */
    private static int rgb(Parser.Params params, int at) {
        var red = Math.clamp(params.get(at, 0), 0, 255);
        var green = Math.clamp(params.get(at + 1, 0), 0, 255);
        var blue = Math.clamp(params.get(at + 2, 0), 0, 255);
        return Style.rgb((red << 16) | (green << 8) | blue);
    }

    // Operating system commands.

    private void operatingSystemCommand(String text) {
        var semicolon = text.indexOf(';');
        var command = (semicolon < 0) ? text : text.substring(0, semicolon);
        var argument = (semicolon < 0) ? "" : text.substring(semicolon + 1);
        switch (command) {
            case "0", "2" -> setTitle(argument);
            case "7" -> workingDirectory = fileUrlPath(argument);
            case "8" -> hyperlink(argument);
            case "4" -> paletteQuery(argument);
            case "10" -> colorQuery(10, argument, foregroundRgb);
            case "11" -> colorQuery(11, argument, backgroundRgb);
            case "9" -> {
                // OSC 9;4 is ConEmu's progress, not a notification.
                if (!argument.startsWith("4;")) {
                    listener.notification("", argument);
                }
            }
            case "777" -> {
                var parts = argument.split(";", 3);
                if ((parts.length >= 2) && parts[0].equals("notify")) {
                    listener.notification(parts[1], (parts.length > 2) ? parts[2] : "");
                }
            }
            case "7501" -> programStatus(argument);
            default -> {
                // The icon title (1), the clipboard (52), shell marks (133) and others are left alone.
            }
        }
    }

    private void hyperlink(String argument) {
        var semicolon = argument.indexOf(';');
        if (semicolon < 0) {
            return;
        }
        var uri = argument.substring(semicolon + 1);
        if (uri.isEmpty()) {
            link = 0;
            return;
        }
        var params = argument.substring(0, semicolon);
        var key = params.contains("id=") ? (params + ";" + uri) : uri;
        var id = hyperlinkIds.get(key);
        if (id == null) {
            if (hyperlinks.size() >= MAX_HYPERLINKS) {
                link = 0;
                return;
            }
            id = hyperlinks.size();
            hyperlinks.add(uri);
            hyperlinkIds.put(key, id);
        }
        link = id;
    }

    private void paletteQuery(String argument) {
        var parts = argument.split(";");
        for (var i = 0; i + 1 < parts.length; i += 2) {
            if (!parts[i + 1].equals("?")) {
                continue;
            }
            try {
                var index = Integer.parseInt(parts[i]);
                if ((index >= 0) && (index < 256)) {
                    var rgb = (index < 16) ? ansiRgb[index] : Style.paletteRgb(index);
                    answer("\u001b]4;" + index + ";" + rgbText(rgb) + "\u001b\\");
                }
            } catch (NumberFormatException _) {
                // Not an index.
            }
        }
    }

    private void colorQuery(int command, String argument, int rgb) {
        if (argument.equals("?")) {
            answer("\u001b]" + command + ";" + rgbText(rgb) + "\u001b\\");
        }
    }

    private static String rgbText(int rgb) {
        var red = (rgb >> 16) & 0xFF;
        var green = (rgb >> 8) & 0xFF;
        var blue = rgb & 0xFF;
        return String.format(Locale.ROOT, "rgb:%02x%02x/%02x%02x/%02x%02x", red, red, green, green, blue, blue);
    }

    /**
     * Reads a program's status report, {@code key=value} fields separated by colons.
     */
    private void programStatus(String argument) {
        var fields = new LinkedHashMap<String, String>();
        for (var field : argument.split(":")) {
            var equals = field.indexOf('=');
            if (equals > 0) {
                fields.put(field.substring(0, equals), field.substring(equals + 1));
            }
        }
        status = Map.copyOf(fields);
        listener.statusChanged(status);
    }

    /**
     * The path of a {@code file://host/path} address, or null when it is not one.
     */
    private static String fileUrlPath(String url) {
        if (!url.startsWith("file://")) {
            return null;
        }
        var slash = url.indexOf('/', "file://".length());
        if (slash < 0) {
            return null;
        }
        var path = url.substring(slash);
        try {
            return URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            return path;
        }
    }

    private void deviceControlString(int marker, String intermediates, int finalChar, String text) {
        if (intermediates.equals("$") && (finalChar == 'q')) {
            // DECRQSS: no setting is reported.
            answer("\u001bP0$r\u001b\\");
        } else if (intermediates.equals("+") && (finalChar == 'q')) {
            // XTGETTCAP: no capability is reported.
            answer("\u001bP0+r" + text + "\u001b\\");
        }
    }

    /**
     * What the parser found, carried out on the screen.
     */
    private final class Handler implements Parser.Handler {

        @Override
        public void print(int codePoint) {
            Terminal.this.print(codePoint);
        }

        @Override
        public void execute(int control) {
            switch (control) {
                case 0x07 -> listener.bell();
                case 0x08 -> {
                    pendingWrap = false;
                    x = Math.max(0, x - 1);
                }
                case 0x09 -> tab(1);
                case 0x0A, 0x0B, 0x0C -> {
                    index();
                    pendingWrap = false;
                    if (newLineMode) {
                        x = 0;
                    }
                }
                case 0x0D -> {
                    x = 0;
                    pendingWrap = false;
                }
                case 0x0E -> shift = 1;
                case 0x0F -> shift = 0;
                default -> {
                    // Other controls do nothing.
                }
            }
        }

        @Override
        public void escape(String intermediates, int finalChar) {
            if (intermediates.isEmpty()) {
                switch (finalChar) {
                    case '7' -> saveCursor();
                    case '8' -> restoreCursor();
                    case 'D' -> {
                        index();
                        pendingWrap = false;
                    }
                    case 'E' -> {
                        index();
                        x = 0;
                        pendingWrap = false;
                    }
                    case 'H' -> tabStops[x] = true;
                    case 'M' -> {
                        reverseIndex();
                        pendingWrap = false;
                    }
                    case 'c' -> fullReset();
                    case '=' -> applicationKeypad = true;
                    case '>' -> applicationKeypad = false;
                    default -> {
                        // ST (\) ends a string; SS2, SS3 and others are left alone.
                    }
                }
                return;
            }
            if (intermediates.equals("#") && (finalChar == '8')) {
                // DECALN fills the screen with E.
                for (var row = 0; row < rows; row++) {
                    screen[row] = new Line(columns, Style.DEFAULT);
                    for (var column = 0; column < columns; column++) {
                        screen[row].set(column, 'E', Style.DEFAULT, 0);
                    }
                }
                return;
            }
            var charset = (finalChar == '0') ? CHARSET_GRAPHICS : CHARSET_ASCII;
            if (intermediates.equals("(")) {
                g0 = charset;
            } else if (intermediates.equals(")")) {
                g1 = charset;
            }
        }

        @Override
        public void csi(int marker, Parser.Params params, String intermediates, int finalChar) {
            if (!intermediates.isEmpty()) {
                intermediateCsi(marker, params, intermediates, finalChar);
                return;
            }
            if (marker == '?') {
                privateCsi(params, finalChar);
                return;
            }
            if (marker == '>') {
                if (finalChar == 'c') {
                    answer("\u001b[>1;10;0c");
                } else if ((finalChar == 'q') && (params.get(0, 0) == 0)) {
                    answer("\u001bP>|decaf4j\u001b\\");
                }
                return;
            }
            if (marker != 0) {
                return;
            }
            switch (finalChar) {
                case '@' -> screen[y].insert(x, params.atLeastOne(0), columns, Style.erased(style));
                case 'A' -> moveVertically(-params.atLeastOne(0));
                case 'B', 'e' -> moveVertically(params.atLeastOne(0));
                case 'C', 'a' -> {
                    x = Math.min(columns - 1, x + params.atLeastOne(0));
                    pendingWrap = false;
                }
                case 'D' -> {
                    x = Math.max(0, x - params.atLeastOne(0));
                    pendingWrap = false;
                }
                case 'E' -> {
                    moveVertically(params.atLeastOne(0));
                    x = 0;
                }
                case 'F' -> {
                    moveVertically(-params.atLeastOne(0));
                    x = 0;
                }
                case 'G', '`' -> {
                    x = Math.clamp(params.atLeastOne(0) - 1, 0, columns - 1);
                    pendingWrap = false;
                }
                case 'H', 'f' -> moveTo(params.atLeastOne(1) - 1, params.atLeastOne(0) - 1);
                case 'I' -> tab(params.atLeastOne(0));
                case 'J' -> eraseInDisplay(params.get(0, 0));
                case 'K' -> eraseInLine(params.get(0, 0));
                case 'L' -> insertLines(params.atLeastOne(0));
                case 'M' -> deleteLines(params.atLeastOne(0));
                case 'P' -> {
                    screen[y].delete(x, params.atLeastOne(0), columns, Style.erased(style));
                    pendingWrap = false;
                }
                case 'S' -> scrollUp(params.atLeastOne(0));
                case 'T' -> scrollDown(params.atLeastOne(0));
                case 'X' -> {
                    screen[y].erase(x, x + params.atLeastOne(0), Style.erased(style));
                    pendingWrap = false;
                }
                case 'Z' -> backTab(params.atLeastOne(0));
                case 'b' -> {
                    if (lastPrinted >= 0) {
                        for (var i = 0; i < Math.min(params.atLeastOne(0), 65535); i++) {
                            Terminal.this.print(lastPrinted);
                        }
                    }
                }
                case 'c' -> {
                    if (params.get(0, 0) == 0) {
                        answer("\u001b[?62;22c");
                    }
                }
                case 'd' -> {
                    var row = params.atLeastOne(0) - 1;
                    y = originMode ? Math.clamp(row + top, top, bottom) : Math.clamp(row, 0, rows - 1);
                    pendingWrap = false;
                }
                case 'g' -> {
                    var mode = params.get(0, 0);
                    if (mode == 0) {
                        tabStops[x] = false;
                    } else if (mode == 3) {
                        Arrays.fill(tabStops, false);
                    }
                }
                case 'h', 'l' -> {
                    for (var i = 0; i < params.count(); i++) {
                        var mode = params.get(i, 0);
                        if (mode == 4) {
                            insertMode = finalChar == 'h';
                        } else if (mode == 20) {
                            newLineMode = finalChar == 'h';
                        }
                    }
                }
                case 'm' -> selectGraphicRendition(params);
                case 'n' -> deviceStatus(0, params.get(0, 0));
                case 'r' -> {
                    var first = params.atLeastOne(0) - 1;
                    var last = (params.get(1, 0) == 0) ? (rows - 1) : (params.get(1, 0) - 1);
                    if ((first < last) && (last < rows)) {
                        top = first;
                        bottom = last;
                        moveTo(0, 0);
                    }
                }
                case 's' -> saveCursor();
                case 'u' -> restoreCursor();
                case 't' -> windowOperation(params);
                default -> {
                    // Not a sequence a terminal of this kind carries out.
                }
            }
        }

        private void privateCsi(Parser.Params params, int finalChar) {
            switch (finalChar) {
                case 'h', 'l' -> {
                    for (var i = 0; i < params.count(); i++) {
                        setDecMode(params.get(i, 0), finalChar == 'h');
                    }
                }
                case 'J' -> eraseInDisplay(params.get(0, 0));
                case 'K' -> eraseInLine(params.get(0, 0));
                case 'n' -> deviceStatus('?', params.get(0, 0));
                default -> {
                    // Saving and restoring modes (s, r), the kitty keyboard query (u) and others are not answered,
                    // which tells the program they are not supported.
                }
            }
        }

        private void intermediateCsi(int marker, Parser.Params params, String intermediates, int finalChar) {
            if (intermediates.equals(" ") && (finalChar == 'q') && (marker == 0)) {
                cursorShape = switch (params.get(0, 0)) {
                    case 3, 4 -> CursorShape.UNDERLINE;
                    case 5, 6 -> CursorShape.BAR;
                    default -> CursorShape.BLOCK;
                };
            } else if (intermediates.equals("!") && (finalChar == 'p')) {
                softReset();
            } else if (intermediates.equals("$") && (finalChar == 'p')) {
                reportMode(marker == '?', params.get(0, 0));
            }
        }

        @Override
        public void osc(String text) {
            operatingSystemCommand(text);
        }

        @Override
        public void dcs(int marker, Parser.Params params, String intermediates, int finalChar, String text) {
            deviceControlString(marker, intermediates, finalChar, text);
        }
    }

    /**
     * The lines scrolled off the top of the main screen, oldest first, up to a limit, in a ring so the oldest goes
     * without moving the rest.
     */
    private static final class Scrollback {

        private final Line[] ring;
        private int first;
        private int size;

        Scrollback(int limit) {
            ring = new Line[limit];
        }

        int size() {
            return size;
        }

        Line get(int index) {
            return ring[(first + index) % ring.length];
        }

        /**
         * Adds a line at the end; returns whether the oldest line was dropped to make room.
         */
        boolean add(Line line) {
            if (ring.length == 0) {
                return true;
            }
            if (size < ring.length) {
                ring[(first + size) % ring.length] = line;
                size++;
                return false;
            }
            ring[first] = line;
            first = (first + 1) % ring.length;
            return true;
        }

        boolean isEmpty() {
            return size == 0;
        }

        Line removeNewest() {
            var at = (first + size - 1) % ring.length;
            var line = ring[at];
            ring[at] = null;
            size--;
            return line;
        }

        void clear() {
            Arrays.fill(ring, null);
            first = 0;
            size = 0;
        }
    }
}
