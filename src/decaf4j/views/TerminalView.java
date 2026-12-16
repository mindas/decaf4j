package decaf4j.views;

import decaf4j.mcp.McpServer;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import decaf4j.terminal.Activity;
import decaf4j.terminal.History;
import decaf4j.terminal.Keys;
import decaf4j.terminal.Line;
import decaf4j.terminal.Session;
import decaf4j.terminal.Style;
import decaf4j.terminal.Terminal;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.font.FontRenderContext;
import java.awt.geom.Path2D;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * A terminal in the main window: a shell running in a {@link Session}, drawn cell by cell in the editor font and the
 * colour scheme's terminal colours, with the lines scrolled off the top kept above it.
 *
 * <p>Every key goes to the program, except the terminal's own actions (Copy, which copies only when text is selected,
 * Paste, scrolling, a new tab) and the keys of the tool windows and of hiding one, as in IntelliJ IDEA's terminal; Tab
 * goes to the program too, not to the next component. The mouse selects text (a word by double-click, a line by
 * triple-click) unless the program asked for the mouse, when it gets the mouse's events, and Shift selects anyway;
 * the wheel scrolls back, or sends the arrow keys to a full-screen program that did not ask for the mouse. Ctrl+click
 * opens a link.
 *
 * <p>Output is read on the session's threads and fed to the terminal on the event thread, in slices, so the window
 * stays responsive while a program writes a lot; a program that draws a frame in one go (synchronized output) is drawn
 * when the frame is done.
 */
final class TerminalView extends JComponent {

    /**
     * What a terminal tells its tab.
     */
    interface Host {

        void titleChanged(TerminalView view);

        /**
         * The program has ended and its output is all shown.
         */
        void ended(TerminalView view, int exitCode);

        void newTab();

        /**
         * Closes the terminal's tab, wherever it is, asking first if a program runs in it.
         */
        void closeTab(TerminalView view);

        /**
         * Moves the terminal between the Terminal tool window and the editor's tabs, to the other one.
         */
        void moveTab(TerminalView view);

        /**
         * Whether the terminal is among the editor's tabs rather than in the Terminal tool window.
         */
        boolean isInEditor(TerminalView view);

        /**
         * Whom the terminal's programs work for, in the Activity Monitor: the window's project.
         */
        CpuUse.Owner cpuOwner();
    }

    static final int SCROLLBACK = 10_000;

    private static final int READY_POLL_MS = 100;

    /**
     * How long a shell must have been quiet after starting for its prompt to count as drawn.
     */
    private static final int READY_QUIET_MS = 300;

    /**
     * How long to wait at most for a shell to go quiet before typing at its prompt anyway.
     */
    private static final int READY_LIMIT_MS = 10_000;

    private static final int PUMP_BYTES = 256 * 1024;
    private static final int INSET = 3;
    private static final Pattern URL = Pattern.compile("(?:https?|file)://[^\\s\"'<>`]+[^\\s\"'<>`.,;:!?)\\]]");
    private static final String WORD_CHARACTERS = "_-./~:@%+#?&=";

    private final Host host;
    /**
     * How long after a paste {@link #typeText} presses Enter.
     */
    private static final int ENTER_AFTER_PASTE_MS = 200;

    private final String name;
    private final Activity activity = new Activity();
    private final Path folder;

    /**
     * The terminal's id, which its programs see as {@code DECAF4J_TERMINAL}, so an agent's calls say where they come
     * from; "" when it has none.
     */
    private final String id;

    /**
     * When the program last wrote something, or 0 before it has.
     */
    private long lastOutputAt;
    private final Session session;
    private final Terminal terminal;
    private final JScrollBar scrollBar = new JScrollBar(JScrollBar.VERTICAL);
    private final JPanel component = new JPanel(new BorderLayout());
    private final AtomicBoolean pumpScheduled = new AtomicBoolean();
    private final Timer frameTimeout;
    private final Map<Integer, Color> colors = new HashMap<>();

    private Font plain;
    private Font bold;
    private Font italic;
    private Font boldItalic;
    private Font fallback;
    private float cellWidth = 8;
    private int cellHeight = 16;
    private int ascent = 12;
    private Color[] palette = new Color[16];
    private Color foreground = Color.LIGHT_GRAY;
    private Color background = Color.BLACK;
    private Color selectionColor = Color.BLUE;
    private Color cursorColor = Color.WHITE;

    /**
     * How many lines the view is scrolled back from the live screen.
     */
    private int scrolledBack;

    /**
     * Where the live screen started, as {@link #lineAt} counts lines, when the view last looked.
     */
    private long lastScreenTop;
    private boolean updatingScrollBar;
    private double wheel;

    private long selectionAnchorLine = -1;
    private int selectionAnchorColumn;
    private long selectionEndLine = -1;
    private int selectionEndColumn;
    private int selectionUnit = 1;
    private boolean suppressTyped;

    /**
     * Starts {@code command} in {@code folder} in a terminal sized to {@code size}, a guess at the space it will have;
     * {@code name} is its tab's title until the program names the window. {@code history} (text with the control
     * sequences that draw it, as {@link History} writes it, or "") is shown first, above the program's output.
     */
    TerminalView(Host host,
                 String name,
                 List<String> command,
                 Path folder,
                 Map<String, String> environment,
                 Dimension size,
                 String history) throws IOException {
        this.host = host;
        this.name = name;
        this.folder = folder;
        this.id = environment.getOrDefault(McpServer.TERMINAL_VARIABLE, "");
        applyTheme();
        var columns = Math.max(20, (int) ((size.width - (2 * INSET)) / cellWidth));
        var rows = Math.max(5, (size.height - (2 * INSET)) / cellHeight);
        session = Session.start(
            command,
            folder,
            environment,
            columns,
            rows,
            SCROLLBACK,
            this::wake,
            code -> SwingUtilities.invokeLater(() -> finish(code))
        );
        terminal = session.terminal();
        CpuUse.watch(session.pid(), command.getFirst(), new CpuUse.Use(Work.TERMINALS.key(), host.cpuOwner(), name));
        // Fed before any of the program's output, which is read on this thread only after the constructor.
        terminal.feed(history);
        terminal.setListener(new Terminal.Listener() {

            @Override
            public void titleChanged(String title) {
                host.titleChanged(TerminalView.this);
            }

            @Override
            public void bell() {
                activity.bell(System.currentTimeMillis());
            }

            @Override
            public void notification(String title, String body) {
                activity.notification(title, body);
            }

            @Override
            public void statusChanged(Map<String, String> status) {
                activity.status(status);
                host.titleChanged(TerminalView.this);
            }
        });
        updateColors();
        frameTimeout = new Timer(200, _ -> repaint());
        frameTimeout.setRepeats(false);
        setFocusable(true);
        setFocusTraversalKeysEnabled(false);
        setOpaque(true);
        component.add(this, BorderLayout.CENTER);
        component.add(scrollBar, BorderLayout.EAST);
        scrollBar.setFocusable(false);
        scrollBar.addAdjustmentListener(_ -> {
            if (!updatingScrollBar && !terminal.isAlternateScreen()) {
                scrolledBack = Math.clamp(terminal.scrollbackSize() - scrollBar.getValue(), 0, terminal.scrollbackSize());
                repaint();
            }
        });
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent event) {
                fitSize();
            }
        });
        var mouse = new Mouse();
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
        Theme.follow(this, () -> {
            applyTheme();
            updateColors();
            fitSize();
            repaint();
        });
        lastScreenTop = screenTop();
        updateScrollBar();
    }

    /**
     * The view with its scroll bar, to put in a tab.
     */
    JComponent component() {
        return component;
    }

    Terminal terminal() {
        return terminal;
    }

    Session session() {
        return session;
    }

    /**
     * The tab's title: what the program calls the window, else the name the terminal was given.
     */
    String title() {
        var title = terminal.title();
        return title.isBlank() ? name : title;
    }

    /**
     * The name the terminal was given, which its tab shows until the program names the window.
     */
    String name() {
        return name;
    }

    /**
     * The folder the program was started in.
     */
    Path folder() {
        return folder;
    }

    String id() {
        return id;
    }

    /**
     * Types {@code text} at the shell's prompt, without Enter, once the shell has drawn it: when it has written
     * something and then gone quiet for a moment. Typed before, the terminal would echo it ahead of the prompt.
     */
    void typeWhenReady(String text) {
        var started = System.currentTimeMillis();
        var timer = new Timer(READY_POLL_MS, null);
        timer.addActionListener(_ -> {
            var now = System.currentTimeMillis();
            if (session.isEnded()) {
                timer.stop();
                return;
            }
            var quiet = (lastOutputAt > 0) && (now - lastOutputAt >= READY_QUIET_MS);
            if (quiet || ((lastOutputAt > 0) && (now - started >= READY_LIMIT_MS))) {
                timer.stop();
                activity.prompted(now);
                session.send(Keys.paste(text, terminal));
            }
        });
        timer.start();
    }

    /**
     * What the program is doing now.
     */
    Activity.State state() {
        return activity.state(System.currentTimeMillis());
    }

    Activity activity() {
        return activity;
    }

    /**
     * Ends the program, as closing a terminal window does.
     */
    void close() {
        session.close();
    }

    // Output.

    private void wake() {
        if (pumpScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(this::pump);
        }
    }

    private void pump() {
        pumpScheduled.set(false);
        var before = terminal.changes();
        var more = session.pump(PUMP_BYTES);
        if (terminal.changes() != before) {
            lastOutputAt = System.currentTimeMillis();
            activity.output(lastOutputAt);
        }
        afterOutput();
        if (more) {
            wake();
        }
    }

    private void finish(int exitCode) {
        CpuUse.ended(session.pid());
        while (!session.isEnded() && session.pump(PUMP_BYTES)) {
            // Shows the last of the output.
        }
        afterOutput();
        activity.exited(exitCode);
        host.ended(this, exitCode);
    }

    /**
     * Keeps the view on the same lines when it is scrolled back and lines scroll off the screen, drops a selection
     * whose lines are gone, and draws the screen unless the program is in the middle of a frame.
     */
    private void afterOutput() {
        var top = screenTop();
        if (scrolledBack > 0) {
            scrolledBack = Math.clamp(scrolledBack + (top - lastScreenTop), 0, terminal.scrollbackSize());
        }
        lastScreenTop = top;
        if ((selectionAnchorLine >= 0) && (Math.min(selectionAnchorLine, selectionEndLine) < terminal.linesDropped())) {
            clearSelection();
        }
        updateScrollBar();
        if (terminal.synchronizedOutput()) {
            frameTimeout.restart();
        } else {
            frameTimeout.stop();
            repaint();
        }
    }

    private void updateScrollBar() {
        updatingScrollBar = true;
        try {
            if (terminal.isAlternateScreen()) {
                scrolledBack = 0;
                scrollBar.setValues(0, terminal.rows(), 0, terminal.rows());
            } else {
                var size = terminal.scrollbackSize();
                scrollBar.setValues(size - scrolledBack, terminal.rows(), 0, size + terminal.rows());
            }
            scrollBar.setUnitIncrement(1);
            scrollBar.setBlockIncrement(Math.max(1, terminal.rows() - 1));
        } finally {
            updatingScrollBar = false;
        }
    }

    // Lines, counted from the first line the terminal ever had, so a place stays the same line as lines scroll off.

    private long screenTop() {
        return terminal.linesDropped() + terminal.scrollbackSize();
    }

    private long viewTop() {
        return screenTop() - scrolledBack;
    }

    private Line lineAt(long index) {
        var dropped = terminal.linesDropped();
        if (index < dropped) {
            return null;
        }
        var scrollback = terminal.scrollbackSize();
        if (index < dropped + scrollback) {
            return terminal.scrollbackLine((int) (index - dropped));
        }
        var row = index - dropped - scrollback;
        return (row < terminal.rows()) ? terminal.line((int) row) : null;
    }

    private void scrollBy(int lines) {
        if (terminal.isAlternateScreen()) {
            return;
        }
        scrolledBack = Math.clamp(scrolledBack - lines, 0, terminal.scrollbackSize());
        updateScrollBar();
        repaint();
    }

    private void scrollToBottom() {
        if (scrolledBack != 0) {
            scrolledBack = 0;
            updateScrollBar();
            repaint();
        }
    }

    // Size, fonts and colours.

    private void applyTheme() {
        var font = Theme.editorFont();
        plain = font.deriveFont(Font.PLAIN);
        bold = font.deriveFont(Font.BOLD);
        italic = font.deriveFont(Font.ITALIC);
        boldItalic = font.deriveFont(Font.BOLD | Font.ITALIC);
        fallback = new Font(Font.MONOSPACED, Font.PLAIN, font.getSize());
        var context = new FontRenderContext(null, true, true);
        cellWidth = (float) plain.getStringBounds("M", context).getWidth();
        var metrics = getFontMetrics(plain);
        cellHeight = metrics.getHeight();
        ascent = metrics.getAscent();
        setFont(plain);
    }

    private void updateColors() {
        Key[] keys = {
            Key.TERMINAL_BLACK,
            Key.TERMINAL_RED,
            Key.TERMINAL_GREEN,
            Key.TERMINAL_YELLOW,
            Key.TERMINAL_BLUE,
            Key.TERMINAL_MAGENTA,
            Key.TERMINAL_CYAN,
            Key.TERMINAL_WHITE,
            Key.TERMINAL_BRIGHT_BLACK,
            Key.TERMINAL_BRIGHT_RED,
            Key.TERMINAL_BRIGHT_GREEN,
            Key.TERMINAL_BRIGHT_YELLOW,
            Key.TERMINAL_BRIGHT_BLUE,
            Key.TERMINAL_BRIGHT_MAGENTA,
            Key.TERMINAL_BRIGHT_CYAN,
            Key.TERMINAL_BRIGHT_WHITE
        };
        palette = new Color[keys.length];
        var rgb = new int[keys.length];
        for (var i = 0; i < keys.length; i++) {
            palette[i] = Theme.color(keys[i]);
            rgb[i] = palette[i].getRGB() & 0xFFFFFF;
        }
        foreground = Theme.color(Key.TEXT);
        background = Theme.color(Key.BACKGROUND);
        selectionColor = Theme.color(Key.SELECTION);
        cursorColor = Theme.color(Key.CARET);
        colors.clear();
        setBackground(background);
        component.setBackground(background);
        if (terminal != null) {
            terminal.setColors(foreground.getRGB() & 0xFFFFFF, background.getRGB() & 0xFFFFFF, rgb);
        }
    }

    /**
     * Makes the terminal as many cells as the view has room for.
     */
    private void fitSize() {
        if ((getWidth() <= 0) || (getHeight() <= 0) || (session == null)) {
            return;
        }
        var columns = Math.max(2, (int) ((getWidth() - (2 * INSET)) / cellWidth));
        var rows = Math.max(1, (getHeight() - (2 * INSET)) / cellHeight);
        terminal.setCellSize(Math.round(cellWidth), cellHeight);
        if ((columns != terminal.columns()) || (rows != terminal.rows())) {
            // The program redraws for its new size; that is not work of its own.
            activity.prompted(System.currentTimeMillis());
        }
        session.resize(columns, rows);
        afterOutput();
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(Math.round(cellWidth * 80) + (2 * INSET), (cellHeight * 10) + (2 * INSET));
    }

    @Override
    public Dimension getMinimumSize() {
        return new Dimension(0, 0);
    }

    private int columnX(int column) {
        return INSET + Math.round(column * cellWidth);
    }

    private Color color(int color, boolean isForeground) {
        if (color == Style.DEFAULT_COLOR) {
            return (isForeground != terminal.reverseVideo()) ? foreground : background;
        }
        var value = Style.value(color);
        if (Style.isIndexed(color) && (value < 16)) {
            return palette[value];
        }
        var cached = colors.get(color);
        if (cached == null) {
            cached = new Color(Style.isIndexed(color) ? Style.paletteRgb(value) : value);
            if (colors.size() > 4096) {
                colors.clear();
            }
            colors.put(color, cached);
        }
        return cached;
    }

    private static Color blend(Color a, Color b) {
        return new Color((a.getRed() + b.getRed()) / 2, (a.getGreen() + b.getGreen()) / 2, (a.getBlue() + b.getBlue()) / 2);
    }

    // Drawing.

    @Override
    protected void paintComponent(Graphics graphics) {
        var g = (Graphics2D) graphics.create();
        try {
            var desktopHints = Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
            if (desktopHints instanceof Map<?, ?> hints) {
                g.addRenderingHints(hints);
            } else {
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            }
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setColor(terminal.reverseVideo() ? foreground : background);
            g.fillRect(0, 0, getWidth(), getHeight());
            var top = viewTop();
            for (var row = 0; row < terminal.rows(); row++) {
                var line = lineAt(top + row);
                if (line != null) {
                    paintLine(g, line, top + row, INSET + (row * cellHeight));
                }
            }
            if ((scrolledBack == 0) && terminal.cursorVisible()) {
                paintCursor(g);
            }
        } finally {
            g.dispose();
        }
    }

    private void paintLine(Graphics2D g, Line line, long index, int y) {
        var columns = Math.min(line.length(), terminal.columns());
        var defaultBackground = terminal.reverseVideo() ? foreground : background;
        var foregrounds = new Color[columns];
        for (var column = 0; column < columns; column++) {
            var style = line.style(column);
            var fg = color(Style.foreground(style), true);
            var bg = color(Style.background(style), false);
            if (Style.has(style, Style.INVERSE)) {
                var swap = fg;
                fg = bg;
                bg = swap;
            }
            if (Style.has(style, Style.FAINT)) {
                fg = blend(fg, bg);
            }
            if (isSelected(index, column)) {
                bg = selectionColor;
            }
            foregrounds[column] = Style.has(style, Style.INVISIBLE) ? null : fg;
            if (!bg.equals(defaultBackground)) {
                g.setColor(bg);
                g.fillRect(columnX(column), y, columnX(column + 1) - columnX(column), cellHeight);
            }
        }
        var run = new StringBuilder();
        var runStart = 0;
        long runStyle = 0;
        Color runColor = null;
        for (var column = 0; column <= columns; column++) {
            var code = (column < columns) ? line.code(column) : Line.BLANK;
            var fg = (column < columns) ? foregrounds[column] : null;
            var style = (column < columns) ? line.style(column) : 0;
            var simple = (column < columns) &&
                (fg != null) &&
                (code > 0x20) &&
                (code < 0x2500) &&
                !line.hasCluster(column) &&
                plain.canDisplay(code);
            var sameRun = simple && fg.equals(runColor) && (Style.flags(style) == Style.flags(runStyle)) && (run.length() > 0);
            if (!sameRun && (run.length() > 0)) {
                drawText(g, run.toString(), runStart, y, runStyle, runColor, column - runStart);
                run.setLength(0);
            }
            if (column == columns) {
                break;
            }
            if (simple) {
                if (run.length() == 0) {
                    runStart = column;
                    runStyle = style;
                    runColor = fg;
                }
                run.appendCodePoint(code);
            } else if ((code > 0x20) && (fg != null)) {
                var wide = (column + 1 < columns) && (line.code(column + 1) == Line.WIDE_TAIL);
                if (TerminalGlyphs.draws(code)) {
                    TerminalGlyphs.draw(g, code, columnX(column), columnX(column + (wide ? 2 : 1)), y, cellHeight, fg);
                } else {
                    drawText(g, line.text(column), column, y, style, fg, wide ? 2 : 1);
                }
            } else if ((code == ' ') && (fg != null) && hasLineDecoration(style)) {
                drawText(g, " ", column, y, style, fg, 1);
            }
        }
    }

    private static boolean hasLineDecoration(long style) {
        var lines = Style.UNDERLINE | Style.DOUBLE_UNDERLINE | Style.CURLY_UNDERLINE | Style.STRIKE | Style.OVERLINE;
        return (Style.flags(style) & lines) != 0;
    }

    private void drawText(Graphics2D g, String text, int column, int y, long style, Color color, int cells) {
        var font = fontFor(style);
        if (font.canDisplayUpTo(text) != -1) {
            font = fallback.deriveFont(font.getStyle());
        }
        g.setFont(font);
        g.setColor(color);
        var x = columnX(column);
        var right = columnX(column + cells);
        if ((cells <= 2) && (text.codePointCount(0, text.length()) == 1)) {
            // A character from another font may be wider than its cells: it is kept to them.
            var clip = g.getClip();
            g.clipRect(x, y, right - x, cellHeight);
            g.drawString(text, x, y + ascent);
            g.setClip(clip);
        } else {
            g.drawString(text, x, y + ascent);
        }
        var flags = Style.flags(style);
        if ((flags & Style.UNDERLINE) != 0) {
            g.fillRect(x, y + ascent + 1, right - x, 1);
        }
        if ((flags & Style.DOUBLE_UNDERLINE) != 0) {
            g.fillRect(x, y + ascent + 1, right - x, 1);
            g.fillRect(x, y + ascent + 3, right - x, 1);
        }
        if ((flags & Style.CURLY_UNDERLINE) != 0) {
            var wave = new Path2D.Float();
            var base = y + ascent + 2;
            wave.moveTo(x, base);
            for (var at = x; at < right; at += 4) {
                wave.quadTo(at + 1, base - 2, at + 2, base);
                wave.quadTo(at + 3, base + 2, at + 4, base);
            }
            var clip = g.getClip();
            g.clipRect(x, y, right - x, cellHeight);
            g.draw(wave);
            g.setClip(clip);
        }
        if ((flags & Style.STRIKE) != 0) {
            g.fillRect(x, y + ((ascent * 2) / 3), right - x, 1);
        }
        if ((flags & Style.OVERLINE) != 0) {
            g.fillRect(x, y, right - x, 1);
        }
    }

    private Font fontFor(long style) {
        var isBold = Style.has(style, Style.BOLD);
        var isItalic = Style.has(style, Style.ITALIC);
        if (isBold && isItalic) {
            return boldItalic;
        }
        if (isBold) {
            return bold;
        }
        return isItalic ? italic : plain;
    }

    private void paintCursor(Graphics2D g) {
        var column = terminal.cursorColumn();
        var row = terminal.cursorRow();
        var line = terminal.line(row);
        var wide = (column + 1 < line.length()) && (line.code(column + 1) == Line.WIDE_TAIL);
        var x = columnX(column);
        var width = columnX(column + (wide ? 2 : 1)) - x;
        var y = INSET + (row * cellHeight);
        g.setColor(cursorColor);
        if (!isFocusOwner()) {
            g.drawRect(x, y, width - 1, cellHeight - 1);
            return;
        }
        switch (terminal.cursorShape()) {
            case BAR -> g.fillRect(x, y, 2, cellHeight);
            case UNDERLINE -> g.fillRect(x, y + cellHeight - 2, width, 2);
            case BLOCK -> {
                g.fillRect(x, y, width, cellHeight);
                var code = line.code(column);
                if ((code > 0x20) && !Style.has(line.style(column), Style.INVISIBLE)) {
                    if (TerminalGlyphs.draws(code)) {
                        TerminalGlyphs.draw(g, code, x, x + width, y, cellHeight, background);
                    } else {
                        drawText(g, line.text(column), column, y, line.style(column) & ~decorations(), background, wide ? 2 : 1);
                    }
                }
            }
        }
    }

    private static long decorations() {
        return ((long) (Style.UNDERLINE | Style.DOUBLE_UNDERLINE | Style.CURLY_UNDERLINE | Style.STRIKE | Style.OVERLINE)) << 52;
    }

    // Selection.

    private boolean hasSelection() {
        return (selectionAnchorLine >= 0) &&
            ((selectionAnchorLine != selectionEndLine) || (selectionAnchorColumn != selectionEndColumn) || (selectionUnit > 1));
    }

    private void clearSelection() {
        selectionAnchorLine = -1;
        selectionEndLine = -1;
        repaint();
    }

    /**
     * The selection's first and last cells, in order: start line, start column, end line, end column (inclusive), its
     * ends widened to whole words or lines when it was made by a double or triple click.
     */
    private long[] selection() {
        var startLine = selectionAnchorLine;
        var startColumn = selectionAnchorColumn;
        var endLine = selectionEndLine;
        var endColumn = selectionEndColumn;
        if ((endLine < startLine) || ((endLine == startLine) && (endColumn < startColumn))) {
            startLine = selectionEndLine;
            startColumn = selectionEndColumn;
            endLine = selectionAnchorLine;
            endColumn = selectionAnchorColumn;
        }
        if (selectionUnit == 3) {
            return new long[] {startLine, 0, endLine, terminal.columns() - 1};
        }
        if (selectionUnit == 2) {
            startColumn = wordEdge(startLine, startColumn, -1);
            endColumn = wordEdge(endLine, endColumn, 1);
        } else if (endColumn > 0) {
            endColumn--;
        }
        return new long[] {startLine, startColumn, endLine, endColumn};
    }

    private int wordEdge(long index, int column, int step) {
        var line = lineAt(index);
        if ((line == null) || (column >= line.length())) {
            return column;
        }
        if (!isWordCell(line, column)) {
            return column;
        }
        var at = column;
        while ((at + step >= 0) && (at + step < line.length()) && isWordCell(line, at + step)) {
            at += step;
        }
        return at;
    }

    private static boolean isWordCell(Line line, int column) {
        var code = line.code(column);
        if (code == Line.WIDE_TAIL) {
            return true;
        }
        return (code > 0x20) && (Character.isLetterOrDigit(code) || (WORD_CHARACTERS.indexOf(code) >= 0));
    }

    private boolean isSelected(long index, int column) {
        if (!hasSelection()) {
            return false;
        }
        var range = selection();
        if ((index < range[0]) || (index > range[2])) {
            return false;
        }
        if ((index == range[0]) && (column < range[1])) {
            return false;
        }
        return (index != range[2]) || (column <= range[3]);
    }

    /**
     * The selected text: each line without the blanks at its end, and lines a program's long line was wrapped onto
     * joined again.
     */
    String selectedText() {
        if (!hasSelection()) {
            return "";
        }
        var range = selection();
        var text = new StringBuilder();
        for (var index = range[0]; index <= range[2]; index++) {
            var line = lineAt(index);
            if (line == null) {
                continue;
            }
            var from = (index == range[0]) ? (int) range[1] : 0;
            var to = (index == range[2]) ? ((int) range[3] + 1) : line.length();
            var part = line.text(from, to);
            if (line.isWrapped() && (index < range[2])) {
                text.append(part);
            } else {
                text.append(part.stripTrailing());
                if (index < range[2]) {
                    text.append('\n');
                }
            }
        }
        return text.toString();
    }

    void selectAll() {
        selectionAnchorLine = terminal.linesDropped();
        selectionAnchorColumn = 0;
        selectionEndLine = screenTop() + terminal.rows() - 1;
        selectionEndColumn = terminal.columns();
        selectionUnit = 1;
        repaint();
    }

    void copy() {
        var text = selectedText();
        if (!text.isEmpty()) {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        }
    }

    void paste() {
        try {
            var contents = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            if (contents instanceof String text) {
                sendTyped(Keys.paste(text, terminal));
            }
        } catch (Exception _) {
            // Nothing to paste as text.
        }
    }

    private void pasteSelection() {
        var selection = Toolkit.getDefaultToolkit().getSystemSelection();
        if (selection == null) {
            return;
        }
        try {
            if (selection.getData(DataFlavor.stringFlavor) instanceof String text) {
                sendTyped(Keys.paste(text, terminal));
            }
        } catch (Exception _) {
            // Nothing selected anywhere.
        }
    }

    void clearBuffer() {
        terminal.clearBuffer();
        clearSelection();
        afterOutput();
    }

    // Keys.

    /**
     * Types {@code text} into the program as a paste, and Enter after it if {@code enter}, a moment later so a program
     * that reads pastes (as agents' prompts do) takes the paste whole before it.
     */
    void typeText(String text, boolean enter) {
        sendTyped(Keys.paste(text, terminal));
        if (enter) {
            var later = new Timer(ENTER_AFTER_PASTE_MS, _ -> sendTyped("\r"));
            later.setRepeats(false);
            later.start();
        }
    }

    /**
     * Sends text to the program as typed: the view goes back to the live screen and the selection is dropped.
     */
    private void sendTyped(String text) {
        if ((text == null) || text.isEmpty()) {
            return;
        }
        if (selectionAnchorLine >= 0) {
            clearSelection();
        }
        scrollToBottom();
        activity.typed(System.currentTimeMillis());
        session.send(text);
    }

    @Override
    protected void processKeyEvent(KeyEvent event) {
        switch (event.getID()) {
            case KeyEvent.KEY_PRESSED -> keyPressed(event);
            case KeyEvent.KEY_TYPED -> keyTyped(event);
            default -> {
                // A release does nothing.
            }
        }
        if (!event.isConsumed()) {
            super.processKeyEvent(event);
        }
    }

    private void keyPressed(KeyEvent event) {
        suppressTyped = false;
        var stroke = KeyStroke.getKeyStrokeForEvent(event);
        var action = terminalAction(stroke);
        if ((action != null) && runAction(action)) {
            event.consume();
            suppressTyped = true;
            return;
        }
        if (isWindowKey(stroke)) {
            return;
        }
        var text = encode(event);
        if (text != null) {
            sendTyped(text);
            suppressTyped = true;
        }
        if (!event.isMetaDown()) {
            event.consume();
        }
    }

    private void keyTyped(KeyEvent event) {
        var typed = event.getKeyChar();
        if (suppressTyped) {
            suppressTyped = false;
            event.consume();
            return;
        }
        if ((typed == KeyEvent.CHAR_UNDEFINED) || (typed < 0x20) || (typed == 0x7F) || event.isMetaDown()) {
            return;
        }
        sendTyped(String.valueOf(typed));
        event.consume();
    }

    /**
     * What a key press sends, or null when it is a character the key-typed event will bring (with its layout, Shift,
     * AltGr or dead keys already applied).
     */
    private String encode(KeyEvent event) {
        var modifiers = 0;
        if (event.isShiftDown()) {
            modifiers |= Keys.SHIFT;
        }
        // On macOS, Option types characters, as in Terminal.app; elsewhere Alt sends ESC before the key.
        var altSends = event.isAltDown() && !event.isAltGraphDown() && !isMac();
        if (altSends) {
            modifiers |= Keys.ALT;
        }
        if (event.isControlDown() && !event.isAltGraphDown()) {
            modifiers |= Keys.CTRL;
        }
        var key = switch (event.getKeyCode()) {
            case KeyEvent.VK_UP, KeyEvent.VK_KP_UP -> Keys.Key.UP;
            case KeyEvent.VK_DOWN, KeyEvent.VK_KP_DOWN -> Keys.Key.DOWN;
            case KeyEvent.VK_LEFT, KeyEvent.VK_KP_LEFT -> Keys.Key.LEFT;
            case KeyEvent.VK_RIGHT, KeyEvent.VK_KP_RIGHT -> Keys.Key.RIGHT;
            case KeyEvent.VK_HOME -> Keys.Key.HOME;
            case KeyEvent.VK_END -> Keys.Key.END;
            case KeyEvent.VK_INSERT -> Keys.Key.INSERT;
            case KeyEvent.VK_DELETE -> Keys.Key.DELETE;
            case KeyEvent.VK_PAGE_UP -> Keys.Key.PAGE_UP;
            case KeyEvent.VK_PAGE_DOWN -> Keys.Key.PAGE_DOWN;
            case KeyEvent.VK_F1 -> Keys.Key.F1;
            case KeyEvent.VK_F2 -> Keys.Key.F2;
            case KeyEvent.VK_F3 -> Keys.Key.F3;
            case KeyEvent.VK_F4 -> Keys.Key.F4;
            case KeyEvent.VK_F5 -> Keys.Key.F5;
            case KeyEvent.VK_F6 -> Keys.Key.F6;
            case KeyEvent.VK_F7 -> Keys.Key.F7;
            case KeyEvent.VK_F8 -> Keys.Key.F8;
            case KeyEvent.VK_F9 -> Keys.Key.F9;
            case KeyEvent.VK_F10 -> Keys.Key.F10;
            case KeyEvent.VK_F11 -> Keys.Key.F11;
            case KeyEvent.VK_F12 -> Keys.Key.F12;
            case KeyEvent.VK_ENTER -> Keys.Key.ENTER;
            case KeyEvent.VK_TAB -> Keys.Key.TAB;
            case KeyEvent.VK_BACK_SPACE -> Keys.Key.BACKSPACE;
            case KeyEvent.VK_ESCAPE -> Keys.Key.ESCAPE;
            default -> null;
        };
        if (key != null) {
            return Keys.key(key, modifiers, terminal);
        }
        if ((modifiers & (Keys.CTRL | Keys.ALT)) == 0) {
            return null;
        }
        var character = characterOf(event);
        if (character < 0) {
            return null;
        }
        return Keys.character(character, modifiers);
    }

    /**
     * The character a key with Ctrl or Alt stands for: the one typed, when the system gives it, else the key's own.
     */
    private static int characterOf(KeyEvent event) {
        var typed = event.getKeyChar();
        if ((typed != KeyEvent.CHAR_UNDEFINED) && (typed >= 0x20) && (typed != 0x7F)) {
            return typed;
        }
        var code = event.getKeyCode();
        if ((code >= KeyEvent.VK_A) && (code <= KeyEvent.VK_Z)) {
            return 'a' + (code - KeyEvent.VK_A);
        }
        if ((code >= KeyEvent.VK_0) && (code <= KeyEvent.VK_9)) {
            return '0' + (code - KeyEvent.VK_0);
        }
        return switch (code) {
            case KeyEvent.VK_SPACE -> ' ';
            case KeyEvent.VK_OPEN_BRACKET -> '[';
            case KeyEvent.VK_CLOSE_BRACKET -> ']';
            case KeyEvent.VK_BACK_SLASH -> '\\';
            case KeyEvent.VK_SLASH -> '/';
            case KeyEvent.VK_MINUS -> '_';
            case KeyEvent.VK_PERIOD -> '.';
            case KeyEvent.VK_COMMA -> ',';
            case KeyEvent.VK_SEMICOLON -> ';';
            case KeyEvent.VK_QUOTE -> '\'';
            case KeyEvent.VK_BACK_QUOTE -> '`';
            case KeyEvent.VK_EQUALS -> '=';
            default -> -1;
        };
    }

    private static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("mac");
    }

    private static IdeAction terminalAction(KeyStroke stroke) {
        for (var action : IdeAction.values()) {
            if ((action.scope() == IdeAction.Scope.TERMINAL) && Keymap.current().keys(action).contains(stroke)) {
                return action;
            }
        }
        return null;
    }

    /**
     * Whether a key belongs to the window even in a terminal: a tool window's, or hiding one.
     */
    static boolean isWindowKey(KeyStroke stroke) {
        var windowActions = List.of(
            IdeAction.TERMINAL_PANEL,
            IdeAction.WORKTREES_PANEL,
            IdeAction.AGENT_NEEDING_YOU,
            IdeAction.PROJECT_PANEL,
            IdeAction.HIDE_TOOL_WINDOW,
            IdeAction.SEARCH_PANEL,
            IdeAction.GIT_PANEL,
            IdeAction.RUN_PANEL,
            IdeAction.DB_PANEL
        );
        for (var action : windowActions) {
            if (Keymap.current().keys(action).contains(stroke)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Carries out a terminal action; returns false when it leaves the key to the program, as Copy does with nothing
     * selected.
     */
    boolean runAction(IdeAction action) {
        switch (action) {
            case TERMINAL_COPY -> {
                if (!hasSelection()) {
                    return false;
                }
                copy();
                clearSelection();
            }
            case TERMINAL_PASTE -> paste();
            case TERMINAL_SELECT_ALL -> selectAll();
            case TERMINAL_CLEAR -> clearBuffer();
            case TERMINAL_NEW_TAB -> host.newTab();
            case TERMINAL_CLOSE_TAB -> host.closeTab(this);
            case TERMINAL_MOVE_TO_EDITOR -> {
                if (host.isInEditor(this)) {
                    return false;
                }
                host.moveTab(this);
            }
            case TERMINAL_MOVE_TO_PANEL -> {
                if (!host.isInEditor(this)) {
                    return false;
                }
                host.moveTab(this);
            }
            case TERMINAL_LINE_UP -> scrollBy(-1);
            case TERMINAL_LINE_DOWN -> scrollBy(1);
            case TERMINAL_PAGE_UP -> scrollBy(-Math.max(1, terminal.rows() - 1));
            case TERMINAL_PAGE_DOWN -> scrollBy(Math.max(1, terminal.rows() - 1));
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    protected void processFocusEvent(FocusEvent event) {
        super.processFocusEvent(event);
        var gained = event.getID() == FocusEvent.FOCUS_GAINED;
        var report = Keys.focus(gained, terminal);
        if (report != null) {
            activity.prompted(System.currentTimeMillis());
            session.send(report);
        }
        repaint();
    }

    // The mouse.

    private int columnAt(int x) {
        return Math.clamp((int) Math.floor((x - INSET) / cellWidth), 0, terminal.columns() - 1);
    }

    /**
     * The cell boundary nearest {@code x}, for selecting: 0 before the first cell, the number of columns after the last.
     */
    private int boundaryAt(int x) {
        return Math.clamp(Math.round((x - INSET) / cellWidth), 0, terminal.columns());
    }

    private int rowAt(int y) {
        return Math.clamp((y - INSET) / cellHeight, 0, terminal.rows() - 1);
    }

    private static int modifiersOf(InputEvent event) {
        var modifiers = 0;
        if (event.isShiftDown()) {
            modifiers |= Keys.SHIFT;
        }
        if (event.isAltDown()) {
            modifiers |= Keys.ALT;
        }
        if (event.isControlDown()) {
            modifiers |= Keys.CTRL;
        }
        return modifiers;
    }

    /**
     * Whether the program gets the mouse: it asked for it, and Shift is not held to select instead.
     */
    private boolean reportsMouse(InputEvent event) {
        return (terminal.mouseTracking() != Terminal.MouseTracking.NONE) && !event.isShiftDown();
    }

    private static int buttonOf(MouseEvent event) {
        if (SwingUtilities.isMiddleMouseButton(event)) {
            return 1;
        }
        return SwingUtilities.isRightMouseButton(event) ? 2 : 0;
    }

    private void report(Keys.MouseAction action, MouseEvent event) {
        var text = Keys.mouse(action, buttonOf(event), columnAt(event.getX()), rowAt(event.getY()), modifiersOf(event), terminal);
        if (text != null) {
            activity.typed(System.currentTimeMillis());
            session.send(text);
        }
    }

    /**
     * The link under the mouse: a hyperlink the program made (OSC 8), or an address written out in the text.
     */
    private String linkAt(MouseEvent event) {
        var index = viewTop() + rowAt(event.getY());
        var line = lineAt(index);
        if (line == null) {
            return null;
        }
        var column = columnAt(event.getX());
        var id = line.link(column);
        if (id != 0) {
            return terminal.hyperlink(id);
        }
        var text = line.text(0, line.length());
        var at = line.text(0, column).length();
        var matcher = URL.matcher(text);
        while (matcher.find()) {
            if ((matcher.start() <= at) && (at < matcher.end())) {
                return matcher.group();
            }
        }
        return null;
    }

    private void showMenu(MouseEvent event) {
        var menu = new JPopupMenu();
        var copy = menuItem(IdeAction.TERMINAL_COPY, this::copy);
        copy.setEnabled(hasSelection());
        menu.add(copy);
        menu.add(menuItem(IdeAction.TERMINAL_PASTE, this::paste));
        menu.add(menuItem(IdeAction.TERMINAL_SELECT_ALL, this::selectAll));
        menu.addSeparator();
        menu.add(menuItem(IdeAction.TERMINAL_CLEAR, this::clearBuffer));
        menu.add(menuItem(IdeAction.TERMINAL_NEW_TAB, host::newTab));
        menu.addSeparator();
        var move = host.isInEditor(this) ? IdeAction.TERMINAL_MOVE_TO_PANEL : IdeAction.TERMINAL_MOVE_TO_EDITOR;
        menu.add(menuItem(move, () -> host.moveTab(this)));
        menu.add(menuItem(IdeAction.TERMINAL_CLOSE_TAB, () -> host.closeTab(this)));
        menu.show(this, event.getX(), event.getY());
    }

    /**
     * An action's item for the context menu, showing its first key as the editor's context menu does.
     */
    private static JMenuItem menuItem(IdeAction action, Runnable run) {
        var item = new JMenuItem(action.label());
        var keys = Keymap.current().keys(action);
        item.setAccelerator(keys.isEmpty() ? null : keys.getFirst());
        item.addActionListener(_ -> run.run());
        return item;
    }

    private final class Mouse extends MouseAdapter {

        private boolean dragging;

        @Override
        public void mousePressed(MouseEvent event) {
            requestFocusInWindow();
            if (reportsMouse(event)) {
                report(Keys.MouseAction.PRESS, event);
                return;
            }
            if (event.isPopupTrigger()) {
                showMenu(event);
                return;
            }
            if (SwingUtilities.isMiddleMouseButton(event)) {
                pasteSelection();
                return;
            }
            if (!SwingUtilities.isLeftMouseButton(event)) {
                return;
            }
            if (event.isControlDown() || event.isMetaDown()) {
                var link = linkAt(event);
                if (link != null) {
                    openLink(link);
                    return;
                }
            }
            var index = viewTop() + rowAt(event.getY());
            var clicks = Math.min(3, event.getClickCount());
            if (event.isShiftDown() && (selectionAnchorLine >= 0) && (clicks == 1)) {
                selectionEndLine = index;
                selectionEndColumn = boundaryAt(event.getX());
            } else {
                selectionUnit = clicks;
                selectionAnchorLine = index;
                selectionAnchorColumn = (clicks == 1) ? boundaryAt(event.getX()) : columnAt(event.getX());
                selectionEndLine = index;
                selectionEndColumn = selectionAnchorColumn;
            }
            dragging = true;
            repaint();
        }

        @Override
        public void mouseReleased(MouseEvent event) {
            if (reportsMouse(event)) {
                report(Keys.MouseAction.RELEASE, event);
                return;
            }
            if (event.isPopupTrigger()) {
                showMenu(event);
                return;
            }
            dragging = false;
            if (hasSelection()) {
                var selection = Toolkit.getDefaultToolkit().getSystemSelection();
                if (selection != null) {
                    selection.setContents(new StringSelection(selectedText()), null);
                }
            } else {
                clearSelection();
            }
        }

        @Override
        public void mouseDragged(MouseEvent event) {
            if (reportsMouse(event)) {
                report(Keys.MouseAction.DRAG, event);
                return;
            }
            if (!dragging) {
                return;
            }
            if (event.getY() < 0) {
                scrollBy(-1);
            } else if (event.getY() > getHeight()) {
                scrollBy(1);
            }
            selectionEndLine = viewTop() + rowAt(event.getY());
            selectionEndColumn = (selectionUnit == 1) ? boundaryAt(event.getX()) : columnAt(event.getX());
            repaint();
        }

        @Override
        public void mouseMoved(MouseEvent event) {
            if (terminal.mouseTracking() == Terminal.MouseTracking.MOVES) {
                report(Keys.MouseAction.MOVE, event);
            }
        }

        @Override
        public void mouseWheelMoved(MouseWheelEvent event) {
            wheel += event.getPreciseWheelRotation();
            var steps = (int) wheel;
            if (steps == 0) {
                return;
            }
            wheel -= steps;
            if (reportsMouse(event)) {
                var action = (steps < 0) ? Keys.MouseAction.WHEEL_UP : Keys.MouseAction.WHEEL_DOWN;
                for (var i = 0; i < Math.abs(steps); i++) {
                    report(action, event);
                }
                return;
            }
            if (terminal.isAlternateScreen()) {
                if (terminal.alternateScroll()) {
                    var key = Keys.key((steps < 0) ? Keys.Key.UP : Keys.Key.DOWN, 0, terminal);
                    activity.typed(System.currentTimeMillis());
                    session.send(key.repeat(Math.abs(steps) * 3));
                }
                return;
            }
            scrollBy(steps * 3);
        }
    }

    /**
     * Opens an address in the system's browser, off the event thread, as the browser may take a moment to start.
     */
    private static void openLink(String link) {
        Thread.ofVirtual().start(() -> {
            try {
                Desktop.getDesktop().browse(URI.create(link));
            } catch (Exception _) {
                Toolkit.getDefaultToolkit().beep();
            }
        });
    }
}
