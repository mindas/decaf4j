package decaf4j.views;

import decaf4j.diff.ChangeSteps;
import decaf4j.diff.WhitespaceMode;
import decaf4j.models.Document;
import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;

/**
 * Two versions of a file side by side, with their differences joined by bands. F7 and Shift+F7 (or Alt+Down and Alt+Up)
 * step through the differences from the caret of the side last focused, as {@link ChangeSteps} says. Opened from a list
 * of files, such as a commit's or the changes not staged, it steps on through the list as IntelliJ IDEA does: F7 with no
 * difference below the caret says that pressing it again goes on to the next file, and pressing it again shows that file
 * in the same window, at its first difference; Shift+F7 with none above goes back the same way, to the previous file's
 * last difference.
 *
 * <p>A side that is a file as it is now (the working tree, the editor's text) can be edited in the window, as in
 * IntelliJ IDEA: it is the document of the file's editor tab, so an edit made here is made in the editor, the
 * differences follow the text as it is typed, and Save saves the file. An edit not saved stays in the tab when the
 * window closes. The other sides, a revision, the index or a file elsewhere, are read-only. Without the IDE, {@link
 * DiffTool} saves the file and asks about an edit not saved when the window closes.
 */
public final class DiffFrame extends JFrame {

    /**
     * One side of a diff: a version of a file to read, or a file to edit.
     */
    public sealed interface Side permits Fixed, Editable {
    }

    /**
     * A version of a file, read-only.
     */
    public value record Fixed(Version version) implements Side {
    }

    /**
     * A file edited in the diff: {@code document} is its editor tab's and {@code save} saves the tab, or without the IDE
     * they are {@link DiffTool}'s. {@code tooltip} says over its title where edits go.
     */
    public value record Editable(String label, Path path, Document document, Runnable save, String tooltip) implements Side {
    }

    /**
     * The two sides of one file's diff.
     */
    public value record Sides(Side left, Side right) {
    }

    /**
     * The files of the list a diff window was opened from, which F7 and Shift+F7 step on to.
     */
    public interface FileList {

        /**
         * The files' names, in the list's order, as the window names them.
         */
        List<String> names();

        /**
         * Reads the sides of the file at {@code index} off the event dispatch thread and hands them to {@code shown} on
         * it. A read that fails says why and does not call {@code shown}.
         */
        void read(int index, Consumer<Sides> shown);
    }

    private static final int SAVED_CHECK_MS = 500;

    private DiffBody body;
    private final JLabel summary = new JLabel();

    /**
     * The list the window steps through, or null when it shows one file only.
     */
    private final FileList files;

    private int fileIndex;

    /**
     * Which way a press of F7 (1) or Shift+F7 (-1) goes on to another file, after the window said so; 0 when the
     * next press steps through this file's differences.
     */
    private int armed;

    /**
     * Counts the files asked for, so a file read after another was asked for is not shown.
     */
    private int fileRequests;

    /**
     * Keeps the editable sides' titles saying whether they are saved: the file can be saved from its tab in the main
     * window, which changes no text here.
     */
    private final Timer savedCheck = new Timer(SAVED_CHECK_MS, _ -> body.updateTitles());

    private WhitespaceMode mode = WhitespaceMode.EXACT;

    /**
     * Asked before the user closes the window, which stays open when it says no.
     */
    private BooleanSupplier mayClose = () -> true;

    /**
     * Two versions, both read-only.
     */
    public DiffFrame(Version leftVersion, Version rightVersion) {
        this(new Fixed(leftVersion), new Fixed(rightVersion));
    }

    public DiffFrame(Side leftSide, Side rightSide) {
        this(new Sides(leftSide, rightSide), null, 0);
    }

    /**
     * The file at {@code index} of {@code files}, whose sides are {@code first}; null {@code files} shows that file only.
     */
    public DiffFrame(Sides first, FileList files, int index) {
        super(Windows.configuration());
        this.files = files;
        fileIndex = index;
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setIconImages(Logo.icons());
        add(toolBar(), BorderLayout.NORTH);
        show(first);
        bindKeys();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                close();
            }

            @Override
            public void windowClosed(WindowEvent event) {
                savedCheck.stop();
                body.release();
            }
        });
        setSize(1400, 900);
        Windows.centreOnOpener(this);
        SwingUtilities.invokeLater(() -> enter(true));
    }

    /**
     * Has {@code mayClose} asked whenever the user closes the window, by its button or the key.
     */
    void askBeforeClosing(BooleanSupplier mayClose) {
        this.mayClose = mayClose;
    }

    private void close() {
        if (mayClose.getAsBoolean()) {
            dispose();
        }
    }

    /**
     * Shows a file's two sides in place of those shown, if any.
     */
    private void show(Sides sides) {
        var onRight = (body == null) || body.usesRightCaret();
        if (body != null) {
            body.release();
            remove(body);
        }
        var sidesNamed = DiffBody.name(sides.left()) + " ↔ " + DiffBody.name(sides.right());
        if (files == null) {
            setTitle("Diff — " + sidesNamed);
        } else {
            setTitle("Diff — " + sidesNamed + " " + position(fileIndex));
        }
        body = new DiffBody(sides.left(), sides.right(), mode, false);
        body.useCaretOf(onRight);
        body.onChange(() -> {
            armed = 0;
            updateSummary();
        });
        armed = 0;
        updateSummary();
        add(body, BorderLayout.CENTER);
        if (body.isEditable()) {
            savedCheck.start();
        } else {
            savedCheck.stop();
        }
        revalidate();
        repaint();
    }

    /**
     * Makes the right side's caret ({@code rightOne}) or the left side's the one F7 and Shift+F7 go from, as focusing
     * that side does; for tests too.
     */
    void useCaretOf(boolean rightOne) {
        body.useCaretOf(rightOne);
    }

    /**
     * Goes to the file's first difference, or its last when coming back to it from the file after it. A file without
     * differences says so, and that F7 goes on to the next file if there is one.
     */
    private void enter(boolean fromStart) {
        var count = body.diff().hunks().size();
        if (count > 0) {
            goTo(fromStart ? 0 : count - 1);
            return;
        }
        if (hasFile(fileIndex + 1)) {
            arm(1);
        } else if (hasFile(fileIndex - 1)) {
            arm(-1);
        }
    }

    /**
     * Saves the files edited in the window that have changes, as Save does in the editor.
     */
    void save() {
        body.save();
    }

    /**
     * The editor of the left or right side, for tests.
     */
    CodeEditor editor(boolean leftOne) {
        return body.editor(leftOne);
    }

    /**
     * The title above the left or right side, for tests.
     */
    String paneTitle(boolean leftOne) {
        return body.title(leftOne);
    }

    /**
     * How many differences there are now, for tests.
     */
    int differences() {
        return body.diff().hunks().size();
    }

    /**
     * The difference stepped to (from 0), or -1 before the first, for tests.
     */
    int currentDifference() {
        return body.current();
    }

    /**
     * The position in the list of the file shown, for tests.
     */
    int fileIndex() {
        return fileIndex;
    }

    /**
     * The text beside the buttons, for tests.
     */
    String summaryText() {
        return summary.getText();
    }

    /**
     * Presses F7 ({@code forward}) or Shift+F7, for tests.
     */
    void step(boolean forward) {
        if (forward) {
            next();
        } else {
            previous();
        }
    }

    private JToolBar toolBar() {
        var bar = new JToolBar();
        bar.setFloatable(false);
        bar.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
        var previous = button("↑ Previous", null, this::previous);
        Keymap.tooltip(previous, IdeAction.PREVIOUS_CHANGE, "Previous difference", "");
        bar.add(previous);
        var next = button("↓ Next", null, this::next);
        Keymap.tooltip(next, IdeAction.NEXT_CHANGE, "Next difference", "");
        bar.add(next);
        bar.addSeparator();
        var whitespace = new JComboBox<>(WhitespaceMode.values());
        whitespace.setSelectedItem(mode);
        whitespace.setMaximumSize(whitespace.getPreferredSize());
        whitespace.addActionListener(_ -> {
            mode = (WhitespaceMode) whitespace.getSelectedItem();
            body.useMode(mode);
            enter(true);
        });
        bar.add(whitespace);
        bar.addSeparator();
        bar.add(summary);
        return bar;
    }

    private void bindKeys() {
        var actions = new EnumMap<IdeAction, Runnable>(IdeAction.class);
        actions.put(IdeAction.NEXT_CHANGE, this::next);
        actions.put(IdeAction.PREVIOUS_CHANGE, this::previous);
        actions.put(IdeAction.CLOSE_DIFF, this::close);
        // Bound whatever is shown: a file stepped on to may be editable. With nothing edited it saves nothing.
        actions.put(IdeAction.SAVE, this::save);
        bindActions(getRootPane(), actions);
    }

    /**
     * The next difference after the caret, as in IntelliJ: the first that starts below the line the caret is on, in the
     * side last focused, wherever the caret is. With none, the next file, once the window has said so; with no next
     * file, nothing.
     */
    private void next() {
        var index = body.nextAfterCaret();
        if (index >= 0) {
            goTo(index);
        } else if (armed == 1) {
            openFile(fileIndex + 1, true);
        } else if (hasFile(fileIndex + 1)) {
            arm(1);
        }
    }

    /**
     * The previous difference before the caret, as in IntelliJ: the last that ends at or above the line the caret is
     * on, so from inside a difference the one before it. With none, the previous file, once the window has said so;
     * with no previous file, nothing.
     */
    private void previous() {
        var index = body.previousBeforeCaret();
        if (index >= 0) {
            goTo(index);
        } else if (armed == -1) {
            openFile(fileIndex - 1, false);
        } else if (hasFile(fileIndex - 1)) {
            arm(-1);
        }
    }

    private boolean hasFile(int index) {
        return (files != null) && (index >= 0) && (index < files.names().size());
    }

    /**
     * Says that the next press of F7 ({@code way} 1) or Shift+F7 (-1) goes on to the next or previous file.
     */
    private void arm(int way) {
        armed = way;
        var count = body.diff().hunks().size();
        var target = fileIndex + way;
        var action = (way > 0) ? IdeAction.NEXT_CHANGE : IdeAction.PREVIOUS_CHANGE;
        var keys = Keymap.current().keys(action);
        var press = keys.isEmpty() ? "Press " + action.label() : "Press " + Keymap.text(keys.getFirst());
        String where;
        if (count == 0) {
            where = "No differences.";
        } else if (way > 0) {
            where = "Last difference.";
        } else {
            where = "First difference.";
        }
        var again = (count == 0) ? "" : " again";
        var which = (way > 0) ? "next" : "previous";
        summary.setText(where + " " + press + again + " for the " + which + " file: " + files.names().get(target) + " " + position(target));
    }

    private void openFile(int index, boolean fromStart) {
        armed = 0;
        var request = ++fileRequests;
        summary.setText("Opening " + files.names().get(index) + "…");
        files.read(index, sides -> {
            if ((request != fileRequests) || !isDisplayable()) {
                return;
            }
            fileIndex = index;
            show(sides);
            enter(fromStart);
        });
    }

    /**
     * Where a file is in the list, such as "(2 of 5)".
     */
    private String position(int index) {
        return "(" + (index + 1) + " of " + files.names().size() + ")";
    }

    /**
     * Shows a difference and puts both sides' carets at its start, so the next step goes on from there.
     */
    private void goTo(int index) {
        body.goTo(index);
    }

    private void updateSummary() {
        var count = body.diff().hunks().size();
        var current = body.current();
        String text;
        if (count == 0) {
            text = (mode == WhitespaceMode.EXACT) ? "No differences" : "No differences (" + mode + ")";
        } else if (current < 0) {
            text = count + ((count == 1) ? " difference" : " differences");
        } else {
            text = "Difference " + (current + 1) + " of " + count;
        }
        summary.setText((files == null) ? text : "File " + (fileIndex + 1) + " of " + files.names().size() + ": " + text);
    }

    static JButton button(String text, String tooltip, Runnable action) {
        var button = new JButton(text);
        button.setToolTipText(tooltip);
        button.setFocusable(false);
        button.addActionListener(_ -> action.run());
        return button;
    }

    /**
     * Binds a key that is not in the keymap, such as Escape to close a small window, anywhere in a window.
     */
    static void bindKey(JComponent root, String keys, Runnable action) {
        var name = "decaf4j." + keys;
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(keys), name);
        root.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                action.run();
            }
        });
    }

    /**
     * Binds actions in a diff or merge window to their keys in the keymap in use, and again whenever it changes.
     */
    static void bindActions(JComponent root, Map<IdeAction, Runnable> actions) {
        for (var entry : actions.entrySet()) {
            var run = entry.getValue();
            root.getActionMap().put(entry.getKey().id(), new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                    run.run();
                }
            });
        }
        Keymap.follow(root, () -> {
            var inputs = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
            inputs.clear();
            for (var action : actions.keySet()) {
                for (var key : Keymap.current().keys(action)) {
                    inputs.put(key, action.id());
                }
            }
        });
    }
}
