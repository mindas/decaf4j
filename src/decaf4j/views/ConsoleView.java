package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.controllers.RunController;
import decaf4j.run.ConsoleLinks;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;

/**
 * The console of one run: what the program prints, stderr in red, decaf4j's own lines (the command, the build's
 * output, the exit code) in grey, and what the user typed in green. A field below takes input for the program, a line
 * at a time; Ctrl+D ends it. The buttons beside run the configuration again and stop the program.
 *
 * <p>The places a line names are links, underlined once the line is complete: a stack trace's frames
 * ({@code Main.java:12} in {@code at app.Main.run(Main.java:12)}) and compilers' {@code File.java:12}; a click opens the
 * line in the editor.
 */
final class ConsoleView extends JPanel {

    /**
     * What the console's buttons and input field do.
     */
    interface Actions {
        void rerun(RunController.Run run);

        void stop(RunController.Run run);

        void input(RunController.Run run, String text);

        void closeInput(RunController.Run run);

        /**
         * Opens the place a link in the console names.
         */
        void open(RunController.Run run, ConsoleLinks.Target target);
    }

    /**
     * The attribute that marks a link's characters; its value is what the link opens.
     */
    private static final Object LINK = new Object() {
        @Override
        public String toString() {
            return "decaf4j.link";
        }
    };

    /**
     * The attribute that tells which output a piece of text is, so it can be coloured again for another scheme.
     */
    private static final Object KIND = new Object() {
        @Override
        public String toString() {
            return "decaf4j.output";
        }
    };

    /**
     * How much text a console keeps: past this, the oldest fifth is dropped.
     */
    private static final int MAX_CHARS = 2_000_000;

    private final JTextPane text = new JTextPane();
    private final StyledDocument document = text.getStyledDocument();
    private final JTextField input = new JTextField();
    private final JButton rerun = button(Icons.RERUN, "Rerun");
    private final JButton stop = button(Icons.STOP, null);
    private final Map<RunController.Output, SimpleAttributeSet> styles = new EnumMap<>(RunController.Output.class);
    private final JToolBar tools = new JToolBar(SwingConstants.VERTICAL);
    private RunController.Run run;

    /**
     * Where the line being printed starts: the lines before it are complete, and their links marked.
     */
    private int lineStart;

    ConsoleView(Actions actions) {
        super(new BorderLayout());
        text.setEditable(false);
        Theme.followEditorFont(text);
        text.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        Theme.follow(this, this::takeColors);
        Keymap.tooltip(stop, IdeAction.STOP, "Stop", "");
        var linkClicks = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                var target = linkAt(event.getPoint());
                if ((target != null) && SwingUtilities.isLeftMouseButton(event) && (run != null)) {
                    actions.open(run, target);
                }
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                var cursor = (linkAt(event.getPoint()) == null) ? Cursor.TEXT_CURSOR : Cursor.HAND_CURSOR;
                text.setCursor(Cursor.getPredefinedCursor(cursor));
            }
        };
        text.addMouseListener(linkClicks);
        text.addMouseMotionListener(linkClicks);
        var scroll = new JScrollPane(text);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        Theme.followEditorFont(input);
        input.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Input for the program: Enter sends a line, Ctrl+D ends the input");
        input.addActionListener(_ -> {
            if (run != null) {
                actions.input(run, input.getText() + "\n");
                input.setText("");
            }
        });
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_D, InputEvent.CTRL_DOWN_MASK), "end-input");
        input.getActionMap().put("end-input", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                if (run != null) {
                    actions.closeInput(run);
                    input.setEnabled(false);
                }
            }
        });
        rerun.addActionListener(_ -> {
            if (run != null) {
                actions.rerun(run);
            }
        });
        stop.addActionListener(_ -> {
            if (run != null) {
                actions.stop(run);
            }
        });
        tools.setFloatable(false);
        tools.add(rerun);
        tools.add(stop);
        var main = new JPanel(new BorderLayout());
        main.add(scroll, BorderLayout.CENTER);
        main.add(input, BorderLayout.SOUTH);
        add(tools, BorderLayout.WEST);
        add(main, BorderLayout.CENTER);
    }

    /**
     * Takes the buttons away, for a console in a view that has them.
     */
    void withoutButtons() {
        remove(tools);
    }

    void clear() {
        text.setText("");
        lineStart = 0;
    }

    /**
     * Ends the line being printed, if one is.
     */
    void startLine() {
        try {
            if ((document.getLength() > 0) && !document.getText(document.getLength() - 1, 1).equals("\n")) {
                append("\n", RunController.Output.OUT);
            }
        } catch (BadLocationException e) {
            throw new IllegalStateException("The last character of a document is in it", e);
        }
    }

    /**
     * Adds a line that is a link as a whole.
     */
    void appendLink(String line, ConsoleLinks.Target target) {
        var start = document.getLength();
        append(line + "\n", RunController.Output.SYSTEM);
        // What was appended may have pushed out the oldest text.
        start = Math.min(start, document.getLength() - line.length() - 1);
        document.setCharacterAttributes(start, line.length(), linkStyle(target), false);
    }

    private static SimpleAttributeSet linkStyle(ConsoleLinks.Target target) {
        var style = new SimpleAttributeSet();
        StyleConstants.setForeground(style, Theme.color(Key.LINK));
        StyleConstants.setUnderline(style, true);
        style.addAttribute(LINK, target);
        return style;
    }

    /**
     * Shows a new run of the configuration, clearing what an earlier one printed.
     */
    void attach(RunController.Run newRun) {
        run = newRun;
        clear();
        input.setText("");
        input.setEnabled(true);
        stop.setEnabled(true);
        rerun.setEnabled(true);
    }

    RunController.Run run() {
        return run;
    }

    void append(String piece, RunController.Output kind) {
        try {
            if (document.getLength() + piece.length() > MAX_CHARS) {
                var removed = Math.min(document.getLength(), MAX_CHARS / 5);
                document.remove(0, removed);
                lineStart = Math.max(0, lineStart - removed);
            }
            document.insertString(document.getLength(), piece, styles.get(kind));
            if (piece.indexOf('\n') >= 0) {
                markLinks();
            }
        } catch (BadLocationException e) {
            throw new IllegalStateException("Appending at the end of a document cannot be out of bounds", e);
        }
        text.setCaretPosition(document.getLength());
    }

    /**
     * Marks the links of the lines completed since the last time.
     */
    private void markLinks() throws BadLocationException {
        var pending = document.getText(lineStart, document.getLength() - lineStart);
        var start = 0;
        for (var end = pending.indexOf('\n'); end >= 0; end = pending.indexOf('\n', start)) {
            for (var link : ConsoleLinks.find(pending.substring(start, end))) {
                var at = lineStart + start + link.start();
                document.setCharacterAttributes(at, link.end() - link.start(), linkStyle(link.target()), false);
            }
            start = end + 1;
        }
        lineStart += start;
    }

    /**
     * What the link under a point of the text opens, or null when there is none.
     */
    private ConsoleLinks.Target linkAt(Point point) {
        var at = text.viewToModel2D(point);
        if ((at < 0) || (at >= document.getLength())) {
            return null;
        }
        var found = document.getCharacterElement(at).getAttributes().getAttribute(LINK);
        return (found instanceof ConsoleLinks.Target target) ? target : null;
    }

    /**
     * The run ended: the program takes no more input and cannot be stopped.
     */
    void finished() {
        input.setEnabled(false);
        stop.setEnabled(false);
    }

    /**
     * Everything the console shows, for tests.
     */
    String text() {
        try {
            return document.getText(0, document.getLength());
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The colour a piece of the console's text is shown in, for tests: the text at the first place {@code piece}
     * shows; null when it does not show.
     */
    Color colorOf(String piece) {
        var at = text().indexOf(piece);
        if (at < 0) {
            return null;
        }
        return StyleConstants.getForeground(document.getCharacterElement(at).getAttributes());
    }

    /**
     * What the links shown open, in order, for tests.
     */
    List<ConsoleLinks.Target> links() {
        var targets = new ArrayList<ConsoleLinks.Target>();
        Object last = null;
        for (var at = 0; at < document.getLength(); at++) {
            var element = document.getCharacterElement(at);
            var found = element.getAttributes().getAttribute(LINK);
            if ((found instanceof ConsoleLinks.Target target) && !found.equals(last)) {
                targets.add(target);
            }
            last = found;
            at = element.getEndOffset() - 1;
        }
        return targets;
    }

    /**
     * Clicks the link that shows {@code piece}, as the user does, for tests. Returns false when there is no link there.
     */
    boolean clickLink(String piece) {
        var at = text().indexOf(piece);
        if (at < 0) {
            return false;
        }
        try {
            var place = text.modelToView2D(at + piece.length() / 2).getBounds();
            var point = new Point(place.x + 1, place.y + place.height / 2);
            if (linkAt(point) == null) {
                return false;
            }
            var click = new MouseEvent(
                text,
                MouseEvent.MOUSE_CLICKED,
                System.currentTimeMillis(),
                0,
                point.x,
                point.y,
                1,
                false,
                MouseEvent.BUTTON1
            );
            text.dispatchEvent(click);
            return true;
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
    }

    JTextField inputField() {
        return input;
    }

    boolean canStop() {
        return stop.isEnabled();
    }

    /**
     * Takes the colours of the scheme in use, for the text there is and the text to come.
     */
    private void takeColors() {
        text.setBackground(Theme.color(Key.BACKGROUND));
        text.setCaretColor(Theme.color(Key.CARET));
        for (var kind : RunController.Output.values()) {
            var style = new SimpleAttributeSet();
            StyleConstants.setForeground(style, colorOf(kind));
            style.addAttribute(KIND, kind);
            styles.put(kind, style);
        }
        // The pieces are listed first and coloured after, as colouring may join or split the document's elements.
        var pieces = new ArrayList<Element>();
        var paragraphs = document.getDefaultRootElement();
        for (var i = 0; i < paragraphs.getElementCount(); i++) {
            var paragraph = paragraphs.getElement(i);
            for (var j = 0; j < paragraph.getElementCount(); j++) {
                pieces.add(paragraph.getElement(j));
            }
        }
        var colored = new ArrayList<Recolor>();
        for (var piece : pieces) {
            var attributes = piece.getAttributes();
            var start = piece.getStartOffset();
            var length = Math.min(piece.getEndOffset(), document.getLength()) - start;
            if (attributes.getAttribute(LINK) != null) {
                colored.add(new Recolor(start, length, Theme.color(Key.LINK)));
            } else if (attributes.getAttribute(KIND) instanceof RunController.Output kind) {
                colored.add(new Recolor(start, length, colorOf(kind)));
            }
        }
        for (var each : colored) {
            var attributes = new SimpleAttributeSet();
            StyleConstants.setForeground(attributes, each.color());
            document.setCharacterAttributes(each.start(), each.length(), attributes, false);
        }
    }

    private value record Recolor(int start, int length, Color color) {
    }

    private static Color colorOf(RunController.Output kind) {
        return switch (kind) {
            case OUT -> Theme.color(Key.TEXT);
            case ERROR -> Theme.color(Key.CONSOLE_ERROR);
            case INPUT -> Theme.color(Key.CONSOLE_INPUT);
            case SYSTEM -> Theme.color(Key.CONSOLE_SYSTEM);
        };
    }

    private static JButton button(Icon icon, String tip) {
        var button = new JButton(icon);
        button.setToolTipText(tip);
        button.setFocusable(false);
        return button;
    }
}
