package decaf4j.views;

import decaf4j.diff.ChangeSteps;
import decaf4j.diff.Hunk;
import decaf4j.diff.TwoWayDiff;
import decaf4j.diff.WhitespaceMode;
import decaf4j.models.Document;
import decaf4j.models.Pos;
import decaf4j.views.DiffFrame.Editable;
import decaf4j.views.DiffFrame.Fixed;
import decaf4j.views.DiffFrame.Side;
import java.awt.Color;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/**
 * Two texts side by side with their differences coloured and joined across the strip between them, scrolling together: the
 * body of a diff window and of local history. An editable side is its file's document, and the differences follow its
 * edits. With {@code takesBack}, each difference has a button that puts the left side's lines in place of the right's.
 */
final class DiffBody extends JPanel {

    private final Side leftSide;
    private final Side rightSide;
    private final DiffPane left;
    private final DiffPane right;
    private final DiffConnector connector;
    private final boolean takesBack;

    /**
     * Its listener on the documents it edits, which outlive it, kept to be removed when it goes.
     */
    private final Document.Listener edited = (_, _, _) -> textEdited();
    private Runnable changed = () -> {
    };
    private TwoWayDiff diff;
    private WhitespaceMode mode;
    private Map<Integer, Hunk> insertedAtLeft = Map.of();
    private Map<Integer, Hunk> deletedAtRight = Map.of();
    private int current = -1;

    /**
     * Whether the caret steps go from is the right side's: the side last focused, the right one at first.
     */
    private boolean caretOnRight = true;

    DiffBody(Side leftSide, Side rightSide, WhitespaceMode mode, boolean takesBack) {
        super(new GridBagLayout());
        this.leftSide = leftSide;
        this.rightSide = rightSide;
        this.mode = mode;
        this.takesBack = takesBack && (rightSide instanceof Editable);
        left = pane(leftSide);
        right = pane(rightSide);
        left.editor().setDecorations(new SideDecorations(true));
        right.editor().setDecorations(new SideDecorations(false));
        followFocus(left, false);
        followFocus(right, true);
        new ScrollLink(left).follow(right, () -> diff.lineMap());
        connector = new DiffConnector(left, right, this::bands);
        recompute();
        layOut();
        for (var side : List.of(leftSide, rightSide)) {
            if (side instanceof Editable editable) {
                editable.document().addListener(edited);
            }
        }
    }

    /**
     * What to do when the differences, or the one stepped to, change.
     */
    void onChange(Runnable action) {
        changed = action;
    }

    boolean isEditable() {
        return (leftSide instanceof Editable) || (rightSide instanceof Editable);
    }

    private void followFocus(DiffPane pane, boolean rightOne) {
        pane.editor().addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
                useCaretOf(rightOne);
            }
        });
    }

    void useCaretOf(boolean rightOne) {
        caretOnRight = rightOne;
    }

    boolean usesRightCaret() {
        return caretOnRight;
    }

    /**
     * Lets go of the documents edited, which stay open in their tabs.
     */
    void release() {
        for (var side : List.of(leftSide, rightSide)) {
            if (side instanceof Editable editable) {
                editable.document().removeListener(edited);
            }
        }
        left.detach();
        right.detach();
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

    static String name(Side side) {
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
        recompute();
        current = Math.min(was, diff.hunks().size() - 1);
        changed.run();
        // A document tells its listeners before it records the edit, so whether it is saved is known only afterwards.
        SwingUtilities.invokeLater(this::updateTitles);
    }

    /**
     * Has the titles say which sides are saved.
     */
    void updateTitles() {
        setIfChanged(left.title(), title(leftSide));
        setIfChanged(right.title(), title(rightSide));
    }

    private static void setIfChanged(JLabel label, String text) {
        if (!text.equals(label.getText())) {
            label.setText(text);
        }
    }

    /**
     * Saves the files edited that have changes, as Save does in the editor.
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
     * Compares the texts another way as to whitespace.
     */
    void useMode(WhitespaceMode chosen) {
        mode = chosen;
        recompute();
        changed.run();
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
        repaintAll();
    }

    private void layOut() {
        var constraints = new GridBagConstraints();
        constraints.fill = GridBagConstraints.BOTH;
        constraints.gridy = 0;
        constraints.weightx = 1;
        constraints.gridx = 0;
        add(left.title(), constraints);
        constraints.gridx = 2;
        add(right.title(), constraints);
        constraints.gridy = 1;
        constraints.weighty = 1;
        constraints.gridx = 0;
        add(left.scrollPane(), constraints);
        constraints.gridx = 1;
        constraints.weightx = 0;
        add(connector, constraints);
        constraints.gridx = 2;
        constraints.weightx = 1;
        add(right.scrollPane(), constraints);
    }

    TwoWayDiff diff() {
        return diff;
    }

    CodeEditor editor(boolean leftOne) {
        return leftOne ? left.editor() : right.editor();
    }

    String title(boolean leftOne) {
        return leftOne ? left.title().getText() : right.title().getText();
    }

    /**
     * The difference stepped to (from 0), or -1 before the first.
     */
    int current() {
        return current;
    }

    /**
     * The first difference that starts below the line the caret is on, in the side last focused, or -1.
     */
    int nextAfterCaret() {
        return ChangeSteps.next(changes(), caretLine());
    }

    /**
     * The last difference that ends at or above the line the caret is on, or -1.
     */
    int previousBeforeCaret() {
        return ChangeSteps.previous(changes(), caretLine());
    }

    /**
     * The differences' lines in the side whose caret steps go from.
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

    /**
     * Shows a difference and puts both sides' carets at its start, so the next step goes on from there.
     */
    void goTo(int index) {
        current = index;
        var hunk = diff.hunks().get(index);
        // The right side first: the left one, revealed last, sets where both are scrolled.
        right.editor().moveCaretTo(new Pos(hunk.toStart(), 0));
        left.reveal(hunk.fromStart());
        changed.run();
        repaintAll();
    }

    private List<DiffConnector.Band> bands() {
        var bands = new ArrayList<DiffConnector.Band>(diff.hunks().size());
        for (var i = 0; i < diff.hunks().size(); i++) {
            var hunk = diff.hunks().get(i);
            var style = DiffStyle.of(hunk.fromLength(), hunk.toLength());
            var button = new DiffConnector.Button(true, Icons.APPLY_RIGHT, "Put these lines back", () -> takeBack(hunk));
            bands.add(new DiffConnector.Band(
                hunk.fromStart(),
                hunk.fromEnd(),
                hunk.toStart(),
                hunk.toEnd(),
                style.background(),
                style.strong(),
                i == current,
                takesBack ? List.of(button) : List.of()
            ));
        }
        return bands;
    }

    /**
     * Puts the left side's lines of a difference in place of the right side's, as one edit that undo takes back.
     */
    void takeBack(Hunk hunk) {
        var document = right.editor().document();
        var lines = left.editor().document().lines().subList(hunk.fromStart(), hunk.fromEnd());
        var text = String.join("\n", lines);
        var last = document.lineCount();
        if (hunk.toEnd() < last) {
            right.editor().replace(new Pos(hunk.toStart(), 0), new Pos(hunk.toEnd(), 0), lines.isEmpty() ? "" : text + "\n");
            return;
        }
        // At the end of the text the line break to take or add is the one before.
        var end = new Pos(last - 1, document.line(last - 1).length());
        if (hunk.toStart() == 0) {
            right.editor().replace(new Pos(0, 0), end, text);
            return;
        }
        var start = new Pos(hunk.toStart() - 1, document.line(hunk.toStart() - 1).length());
        right.editor().replace(start, end, lines.isEmpty() ? "" : "\n" + text);
    }

    private void repaintAll() {
        left.editor().repaint();
        right.editor().repaint();
        if (connector != null) {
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
}
