package decaf4j.views;

import decaf4j.diff.ChangeSteps;
import decaf4j.diff.Hunk;
import decaf4j.diff.TwoWayDiff;
import decaf4j.diff.WhitespaceMode;
import decaf4j.models.Document;
import decaf4j.models.Pos;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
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
import javax.swing.JPanel;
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

    private DiffPane left;
    private DiffPane right;
    private Side leftSide;
    private Side rightSide;
    private JPanel center;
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
     * Its listener on the documents it edits, which outlive it, kept to be removed when it closes.
     */
    private final Document.Listener edited = (_, _, _) -> textEdited();

    /**
     * Keeps the editable sides' titles saying whether they are saved: the file can be saved from its tab in the main
     * window, which changes no text here.
     */
    private final Timer savedCheck = new Timer(SAVED_CHECK_MS, _ -> updateTitles());

    private final List<JComponent> connectors = new ArrayList<>();
    private TwoWayDiff diff;
    private WhitespaceMode mode = WhitespaceMode.EXACT;
    private Map<Integer, Hunk> insertedAtLeft = Map.of();
    private Map<Integer, Hunk> deletedAtRight = Map.of();
    private int current = -1;

    /**
     * Asked before the user closes the window, which stays open when it says no.
     */
    private BooleanSupplier mayClose = () -> true;

    /**
     * Whether the caret F7 and Shift+F7 go from is the right side's: the side last focused, the right one at first.
     */
    private boolean caretOnRight = true;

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
                release();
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
        if (center != null) {
            release();
            remove(center);
            connectors.clear();
        }
        leftSide = sides.left();
        rightSide = sides.right();
        var sidesNamed = name(leftSide) + " ↔ " + name(rightSide);
        if (files == null) {
            setTitle("Diff — " + sidesNamed);
        } else {
            setTitle("Diff — " + sidesNamed + " " + position(fileIndex));
        }
        left = pane(leftSide);
        right = pane(rightSide);
        left.editor().setDecorations(new SideDecorations(true));
        right.editor().setDecorations(new SideDecorations(false));
        followFocus(left, false);
        followFocus(right, true);
        new ScrollLink(left).follow(right, () -> diff.lineMap());
        armed = 0;
        recompute();
        center = panes();
        add(center, BorderLayout.CENTER);
        var editing = false;
        for (var side : List.of(leftSide, rightSide)) {
            if (side instanceof Editable editable) {
                editable.document().addListener(edited);
                editing = true;
            }
        }
        if (editing) {
            savedCheck.start();
        } else {
            savedCheck.stop();
        }
        revalidate();
        repaint();
    }

    private void followFocus(DiffPane pane, boolean rightOne) {
        pane.editor().addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
                useCaretOf(rightOne);
            }
        });
    }

    /**
     * Makes the right side's caret ({@code rightOne}) or the left side's the one F7 and Shift+F7 go from, as focusing
     * that side does; for tests too.
     */
    void useCaretOf(boolean rightOne) {
        caretOnRight = rightOne;
    }

    /**
     * Lets go of the sides shown: the documents edited stay open in their tabs.
     */
    private void release() {
        for (var side : List.of(leftSide, rightSide)) {
            if (side instanceof Editable editable) {
                editable.document().removeListener(edited);
            }
        }
        left.detach();
        right.detach();
    }

    /**
     * Goes to the file's first difference, or its last when coming back to it from the file after it. A file without
     * differences says so, and that F7 goes on to the next file if there is one.
     */
    private void enter(boolean fromStart) {
        var count = diff.hunks().size();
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

    private static DiffPane pane(Side side) {
        return switch (side) {
            case Fixed(var version) -> {
                yield new DiffPane(version.title(), version.path().toString(), Document.fromText(version.text()), version.path(), false);
            }
            case Editable(_, var path, var document, _, var tooltip) -> new DiffPane(title(side), tooltip, document, path, true);
        };
    }

    /**
     * A side's title over it: its name, and for an edited file that is not saved, a star.
     */
    private static String title(Side side) {
        var unsaved = (side instanceof Editable editable) && editable.document().isModified();
        return unsaved ? name(side) + " *" : name(side);
    }

    private static String name(Side side) {
        return switch (side) {
            case Fixed(var version) -> version.title();
            case Editable(var label, var path, _, _, _) -> label + " — " + path.getFileName();
        };
    }

    /**
     * An edited side changed: the differences are worked out again at once, so they match the text when it is next
     * painted, staying on the difference they were on.
     */
    private void textEdited() {
        var was = current;
        armed = 0;
        recompute();
        current = Math.min(was, diff.hunks().size() - 1);
        updateSummary();
        // A document tells its listeners before it records the edit, so whether it is saved is known only afterwards.
        SwingUtilities.invokeLater(this::updateTitles);
    }

    private void updateTitles() {
        setIfChanged(left.title(), title(leftSide));
        setIfChanged(right.title(), title(rightSide));
    }

    private static void setIfChanged(JLabel label, String text) {
        if (!text.equals(label.getText())) {
            label.setText(text);
        }
    }

    /**
     * Saves the files edited in the window that have changes, as Save does in the editor.
     */
    void save() {
        for (var side : List.of(leftSide, rightSide)) {
            if ((side instanceof Editable editable) && editable.document().isModified()) {
                editable.save().run();
            }
        }
        updateTitles();
    }

    /**
     * The editor of the left or right side, for tests.
     */
    CodeEditor editor(boolean leftOne) {
        return leftOne ? left.editor() : right.editor();
    }

    /**
     * The title above the left or right side, for tests.
     */
    String paneTitle(boolean leftOne) {
        return leftOne ? left.title().getText() : right.title().getText();
    }

    /**
     * How many differences there are now, for tests.
     */
    int differences() {
        return diff.hunks().size();
    }

    /**
     * The difference stepped to (from 0), or -1 before the first, for tests.
     */
    int currentDifference() {
        return current;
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

    private void recompute() {
        // Copies: an edited side's lines change under the diff, which must keep the text it was worked out from.
        var leftLines = List.copyOf(left.editor().document().lines());
        var rightLines = List.copyOf(right.editor().document().lines());
        diff = TwoWayDiff.compare(leftLines, rightLines, mode);
        var inserted = new HashMap<Integer, Hunk>();
        var deleted = new HashMap<Integer, Hunk>();
        for (var hunk : diff.hunks()) {
            if (hunk.fromLength() == 0) {
                inserted.put(hunk.fromStart(), hunk);
            }
            if (hunk.toLength() == 0) {
                deleted.put(hunk.toStart(), hunk);
            }
        }
        insertedAtLeft = inserted;
        deletedAtRight = deleted;
        current = -1;
        updateSummary();
        repaintAll();
    }

    private JPanel panes() {
        var connector = new DiffConnector(left, right, this::bands);
        connectors.add(connector);
        var panel = new JPanel(new GridBagLayout());
        var constraints = new GridBagConstraints();
        constraints.fill = GridBagConstraints.BOTH;
        constraints.gridy = 0;
        constraints.weightx = 1;
        constraints.gridx = 0;
        panel.add(left.title(), constraints);
        constraints.gridx = 2;
        panel.add(right.title(), constraints);
        constraints.gridy = 1;
        constraints.weighty = 1;
        constraints.gridx = 0;
        panel.add(left.scrollPane(), constraints);
        constraints.gridx = 1;
        constraints.weightx = 0;
        panel.add(connector, constraints);
        constraints.gridx = 2;
        constraints.weightx = 1;
        panel.add(right.scrollPane(), constraints);
        return panel;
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
            recompute();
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
        var index = ChangeSteps.next(changes(), caretLine());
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
        var index = ChangeSteps.previous(changes(), caretLine());
        if (index >= 0) {
            goTo(index);
        } else if (armed == -1) {
            openFile(fileIndex - 1, false);
        } else if (hasFile(fileIndex - 1)) {
            arm(-1);
        }
    }

    /**
     * The differences' lines in the side whose caret F7 and Shift+F7 go from.
     */
    private List<ChangeSteps.Range> changes() {
        var ranges = new ArrayList<ChangeSteps.Range>(diff.hunks().size());
        for (var hunk : diff.hunks()) {
            if (caretOnRight) {
                ranges.add(new ChangeSteps.Range(hunk.toStart(), hunk.toEnd()));
            } else {
                ranges.add(new ChangeSteps.Range(hunk.fromStart(), hunk.fromEnd()));
            }
        }
        return ranges;
    }

    private int caretLine() {
        return (caretOnRight ? right : left).editor().caret().line();
    }

    private boolean hasFile(int index) {
        return (files != null) && (index >= 0) && (index < files.names().size());
    }

    /**
     * Says that the next press of F7 ({@code way} 1) or Shift+F7 (-1) goes on to the next or previous file.
     */
    private void arm(int way) {
        armed = way;
        var count = diff.hunks().size();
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
        armed = 0;
        current = index;
        var hunk = diff.hunks().get(index);
        // The right side first: the left one, revealed last, sets where both are scrolled.
        right.editor().moveCaretTo(new Pos(hunk.toStart(), 0));
        left.reveal(hunk.fromStart());
        updateSummary();
        repaintAll();
    }

    private void updateSummary() {
        var count = diff.hunks().size();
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

    private List<DiffConnector.Band> bands() {
        var bands = new ArrayList<DiffConnector.Band>(diff.hunks().size());
        for (var i = 0; i < diff.hunks().size(); i++) {
            var hunk = diff.hunks().get(i);
            var style = DiffStyle.of(hunk.fromLength(), hunk.toLength());
            bands.add(new DiffConnector.Band(
                hunk.fromStart(),
                hunk.fromEnd(),
                hunk.toStart(),
                hunk.toEnd(),
                style.background(),
                style.strong(),
                i == current,
                List.of()
            ));
        }
        return bands;
    }

    private void repaintAll() {
        left.editor().repaint();
        right.editor().repaint();
        for (var connector : connectors) {
            connector.repaint();
        }
    }

    /**
     * Colours one side's lines by the hunk they belong to.
     */
    private final class SideDecorations implements CodeEditor.Decorations {

        private final boolean isLeft;

        SideDecorations(boolean isLeft) {
            this.isLeft = isLeft;
        }

        @Override
        public Color background(int line) {
            var index = isLeft ? diff.hunkOfLeftLine(line) : diff.hunkOfRightLine(line);
            if (index < 0) {
                return null;
            }
            var hunk = diff.hunks().get(index);
            return DiffStyle.of(hunk.fromLength(), hunk.toLength()).background();
        }

        @Override
        public int[] spans(int line) {
            return isLeft ? diff.leftSpans(line) : diff.rightSpans(line);
        }

        @Override
        public Color spanColor(int line) {
            return DiffStyle.MODIFIED.strong();
        }

        @Override
        public Color markerAbove(int line) {
            var hunk = isLeft ? insertedAtLeft.get(line) : deletedAtRight.get(line);
            return (hunk == null) ? null : DiffStyle.of(hunk.fromLength(), hunk.toLength()).strong();
        }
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
