package decaf4j.views;

import decaf4j.diff.ChangeSteps;
import decaf4j.diff.MergeChunk;
import decaf4j.diff.MergeResult;
import decaf4j.diff.Side;
import decaf4j.diff.TextLines;
import decaf4j.diff.WhitespaceMode;
import decaf4j.models.Document;
import decaf4j.models.Pos;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JToolBar;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

/**
 * A three-way merge: our version on the left, the result in the middle, their version on the right. The result starts
 * as the common ancestor with the changes that do not conflict already applied. Each remaining change has a band to
 * the result with buttons to apply it (» from the left, « from the right) or to ignore it (×); in a conflict, the second
 * side applied goes after the first. A chunk's ↺ button puts its text back to the base, so its changes can be merged
 * again by hand. The result can also be edited directly, and is saved to the output file.
 */
public final class MergeFrame extends JFrame {

    private final Version base;
    private final Version ours;
    private final Version theirs;
    private final Path output;
    private final Consumer<Path> onSaved;
    private final JLabel summary = new JLabel();
    private final JPanel content = new JPanel(new BorderLayout());
    private WhitespaceMode mode = WhitespaceMode.EXACT;
    private MergeResult merge;
    private DiffPane oursPane;
    private DiffPane resultPane;
    private DiffPane theirsPane;
    private final List<DiffConnector> connectors = new ArrayList<>();
    private final List<Map<Integer, Integer>> emptyOnSide = new ArrayList<>();
    private Map<Integer, Integer> emptyInResult = Map.of();
    private int current = -1;

    /**
     * The side pane whose caret F7 and Shift+F7 go from, the one last focused; null for the result, as at first.
     */
    private Side caretSide;
    private boolean saved;

    /**
     * Opens a merge of {@code ours} and {@code theirs} into {@code output}. {@code onSaved} hears of each save, and
     * {@code onClosed} runs once the window has closed.
     */
    public MergeFrame(Version base, Version ours, Version theirs, Path output, Consumer<Path> onSaved, Runnable onClosed) {
        super(Windows.configuration());
        this.base = base;
        this.ours = ours;
        this.theirs = theirs;
        this.output = output;
        this.onSaved = onSaved;
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setIconImages(Logo.icons());
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                close();
            }

            @Override
            public void windowClosed(WindowEvent event) {
                onClosed.run();
            }
        });
        add(toolBar(), BorderLayout.NORTH);
        add(content, BorderLayout.CENTER);
        build();
        bindKeys();
        setSize(1600, 950);
        Windows.centreOnOpener(this);
        SwingUtilities.invokeLater(this::goToFirst);
    }

    /**
     * Tells whether the result was saved at least once.
     */
    public boolean wasSaved() {
        return saved;
    }

    public MergeResult merge() {
        return merge;
    }

    /**
     * Applies a side's change to the chunk with the given index, as its button does.
     */
    public void apply(int chunk, Side side) {
        merge.apply(chunk, side);
    }

    /**
     * Saves the result without asking about unresolved changes; returns false if writing failed.
     */
    public boolean saveQuietly() {
        try {
            merge.save(output);
            saved = true;
            refresh();
            onSaved.accept(output);
            return true;
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Cannot save " + output + ":\n" + e.getMessage(), "Save", JOptionPane.ERROR_MESSAGE);
            return false;
        }
    }

    List<DiffConnector> connectors() {
        return connectors;
    }

    DiffPane resultPane() {
        return resultPane;
    }

    /**
     * The headings of the three panes, left to right.
     */
    List<String> paneTitles() {
        return List.of(oursPane.title().getText(), resultPane.title().getText(), theirsPane.title().getText());
    }

    private void build() {
        merge = MergeResult.create(TextLines.of(base.text()), TextLines.of(ours.text()), TextLines.of(theirs.text()), mode, true);
        oursPane = new DiffPane(ours.title(), ours.path().toString(), Document.fromText(ours.text()), ours.path(), false);
        resultPane = new DiffPane("Result — " + output.getFileName(), output.toString(), merge.document(), output, true);
        theirsPane = new DiffPane(theirs.title(), theirs.path().toString(), Document.fromText(theirs.text()), theirs.path(), false);
        oursPane.editor().setDecorations(new SideDecorations(Side.OURS));
        theirsPane.editor().setDecorations(new SideDecorations(Side.THEIRS));
        resultPane.editor().setDecorations(new ResultDecorations());
        followFocus(oursPane, Side.OURS);
        followFocus(resultPane, null);
        followFocus(theirsPane, Side.THEIRS);
        connectors.clear();
        connectors.add(new DiffConnector(oursPane, resultPane, () -> bands(Side.OURS)));
        connectors.add(new DiffConnector(resultPane, theirsPane, () -> bands(Side.THEIRS)));
        new ScrollLink(resultPane)
            .follow(oursPane, () -> merge.lineMap(Side.OURS))
            .follow(theirsPane, () -> merge.lineMap(Side.THEIRS));
        emptyOnSide.clear();
        for (var side : Side.values()) {
            var empty = new HashMap<Integer, Integer>();
            for (var i = 0; i < merge.chunks().size(); i++) {
                var chunk = merge.chunks().get(i);
                if (chunk.changes(side) && (chunk.start(side) == chunk.end(side))) {
                    empty.put(chunk.start(side), i);
                }
            }
            emptyOnSide.add(empty);
        }
        merge.addListener(this::refresh);
        current = -1;
        content.removeAll();
        content.add(panes(), BorderLayout.CENTER);
        content.revalidate();
        refresh();
    }

    private JPanel panes() {
        var panel = new JPanel(new GridBagLayout());
        var constraints = new GridBagConstraints();
        constraints.fill = GridBagConstraints.BOTH;
        var panes = List.of(oursPane, resultPane, theirsPane);
        for (var i = 0; i < panes.size(); i++) {
            constraints.gridx = i * 2;
            constraints.gridy = 0;
            constraints.weightx = 1;
            constraints.weighty = 0;
            panel.add(panes.get(i).title(), constraints);
            constraints.gridy = 1;
            constraints.weighty = 1;
            panel.add(panes.get(i).scrollPane(), constraints);
            if (i < connectors.size()) {
                constraints.gridx = (i * 2) + 1;
                constraints.weightx = 0;
                panel.add(connectors.get(i), constraints);
            }
        }
        return panel;
    }

    private JToolBar toolBar() {
        var bar = new JToolBar();
        bar.setFloatable(false);
        bar.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
        var previous = DiffFrame.button("↑ Previous", null, () -> step(-1));
        Keymap.tooltip(previous, IdeAction.PREVIOUS_CHANGE, "Previous change", "");
        bar.add(previous);
        var next = DiffFrame.button("↓ Next", null, () -> step(1));
        Keymap.tooltip(next, IdeAction.NEXT_CHANGE, "Next change", "");
        bar.add(next);
        bar.addSeparator();
        bar.add(DiffFrame.button("Apply Non-Conflicting", "Apply every change that does not conflict", () -> merge.applyNonConflicting()));
        bar.add(DiffFrame.button("Accept Left", "Resolve every change with our version", () -> merge.acceptAll(Side.OURS)));
        bar.add(DiffFrame.button("Accept Right", "Resolve every change with their version", () -> merge.acceptAll(Side.THEIRS)));
        bar.addSeparator();
        var whitespace = new JComboBox<>(WhitespaceMode.values());
        whitespace.setSelectedItem(mode);
        whitespace.setMaximumSize(whitespace.getPreferredSize());
        whitespace.addActionListener(_ -> changeMode(whitespace));
        bar.add(whitespace);
        bar.addSeparator();
        bar.add(summary);
        bar.addSeparator();
        var save = DiffFrame.button("Save", null, this::save);
        Keymap.tooltip(save, IdeAction.SAVE_MERGE, "Save the result", "");
        bar.add(save);
        return bar;
    }

    private void bindKeys() {
        var actions = new EnumMap<IdeAction, Runnable>(IdeAction.class);
        actions.put(IdeAction.NEXT_CHANGE, () -> step(1));
        actions.put(IdeAction.PREVIOUS_CHANGE, () -> step(-1));
        actions.put(IdeAction.ACCEPT_LEFT, () -> applyToCurrent(Side.OURS));
        actions.put(IdeAction.ACCEPT_RIGHT, () -> applyToCurrent(Side.THEIRS));
        actions.put(IdeAction.REVERT_CHANGE, this::revertCurrent);
        actions.put(IdeAction.SAVE_MERGE, this::save);
        DiffFrame.bindActions(getRootPane(), actions);
    }

    private void changeMode(JComboBox<WhitespaceMode> whitespace) {
        var chosen = (WhitespaceMode) whitespace.getSelectedItem();
        if (chosen == mode) {
            return;
        }
        if (merge.document().version() > 0) {
            var choice = JOptionPane.showConfirmDialog(
                this,
                "Merge again with \"" + chosen + "\"? Changes made to the result are lost.",
                "Whitespace",
                JOptionPane.OK_CANCEL_OPTION
            );
            if (choice != JOptionPane.OK_OPTION) {
                whitespace.setSelectedItem(mode);
                return;
            }
        }
        mode = chosen;
        build();
        goToFirst();
    }

    private void goToFirst() {
        var target = -1;
        for (var i = 0; i < merge.chunks().size(); i++) {
            if (!merge.isResolved(i)) {
                target = i;
                break;
            }
            if ((target < 0) && (merge.chunks().get(i).kind() != MergeChunk.Kind.UNCHANGED)) {
                target = i;
            }
        }
        if (target >= 0) {
            goTo(target);
        }
    }

    private void followFocus(DiffPane pane, Side side) {
        pane.editor().addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
                useCaretOf(side);
            }
        });
    }

    /**
     * Makes a side pane's caret, or the result's for null, the one F7 and Shift+F7 go from, as focusing that pane does;
     * for tests too.
     */
    void useCaretOf(Side side) {
        caretSide = side;
    }

    /**
     * Moves to the next (1) or previous (-1) changed chunk from the caret, as in IntelliJ: the first that starts below
     * the caret's line in the pane last focused, or the last that ends at or above it.
     */
    private void step(int direction) {
        var chunks = new ArrayList<Integer>();
        var ranges = new ArrayList<ChangeSteps.Range>();
        for (var i = 0; i < merge.chunks().size(); i++) {
            var chunk = merge.chunks().get(i);
            if (chunk.kind() == MergeChunk.Kind.UNCHANGED) {
                continue;
            }
            chunks.add(i);
            if (caretSide == null) {
                ranges.add(new ChangeSteps.Range(merge.resultStart(i), merge.resultEnd(i)));
            } else {
                ranges.add(new ChangeSteps.Range(chunk.start(caretSide), chunk.end(caretSide)));
            }
        }
        var caretLine = pane(caretSide).editor().caret().line();
        var index = (direction > 0) ? ChangeSteps.next(ranges, caretLine) : ChangeSteps.previous(ranges, caretLine);
        if (index >= 0) {
            goTo(chunks.get(index));
        }
    }

    private DiffPane pane(Side side) {
        if (side == null) {
            return resultPane;
        }
        return (side == Side.OURS) ? oursPane : theirsPane;
    }

    /**
     * Shows a chunk and puts the three panes' carets at its start, so the next step goes on from there.
     */
    private void goTo(int chunk) {
        current = chunk;
        var lines = merge.chunks().get(chunk);
        // The result last: it sets where the panes are scrolled.
        oursPane.editor().moveCaretTo(new Pos(lines.start(Side.OURS), 0));
        theirsPane.editor().moveCaretTo(new Pos(lines.start(Side.THEIRS), 0));
        resultPane.reveal(merge.resultStart(chunk));
        refresh();
    }

    /**
     * Applies a side's change to the chunk under the result's caret, or else to the current chunk.
     */
    private void applyToCurrent(Side side) {
        var chunk = chunkAtCaretOrCurrent();
        if (chunk >= 0) {
            current = chunk;
            merge.apply(chunk, side);
        }
    }

    /**
     * Puts the chunk under the result's caret, or else the current chunk, back to the base text.
     */
    private void revertCurrent() {
        var chunk = chunkAtCaretOrCurrent();
        if (chunk >= 0) {
            current = chunk;
            merge.revert(chunk);
        }
    }

    private int chunkAtCaretOrCurrent() {
        var atCaret = merge.chunkAtResultLine(resultPane.editor().caret().line());
        if ((atCaret >= 0) && (merge.chunks().get(atCaret).kind() != MergeChunk.Kind.UNCHANGED)) {
            return atCaret;
        }
        return current;
    }

    private void save() {
        var unresolved = merge.unresolvedCount();
        if (unresolved > 0) {
            var choice = JOptionPane.showConfirmDialog(
                this,
                unresolved + ((unresolved == 1) ? " change is" : " changes are") + " not resolved yet. Save anyway?",
                "Save",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE
            );
            if (choice != JOptionPane.OK_OPTION) {
                return;
            }
        }
        saveQuietly();
    }

    private void close() {
        if (saved && !merge.document().isModified()) {
            dispose();
            return;
        }
        var choice = JOptionPane.showOptionDialog(
            this,
            "Save the merge result to " + output + "?",
            "Close",
            JOptionPane.YES_NO_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            new Object[] {"Save", "Don't Save", "Cancel"},
            "Save"
        );
        if (choice == 0) {
            save();
            if (saved && !merge.document().isModified()) {
                dispose();
            }
        } else if (choice == 1) {
            dispose();
        }
    }

    private void refresh() {
        var empty = new HashMap<Integer, Integer>();
        for (var i = 0; i < merge.chunks().size(); i++) {
            var chunk = merge.chunks().get(i);
            if ((chunk.kind() != MergeChunk.Kind.UNCHANGED) && (merge.resultStart(i) == merge.resultEnd(i))) {
                empty.put(merge.resultStart(i), i);
            }
        }
        emptyInResult = empty;
        var changes = 0;
        for (var chunk : merge.chunks()) {
            if (chunk.kind() != MergeChunk.Kind.UNCHANGED) {
                changes++;
            }
        }
        var unresolved = merge.unresolvedCount();
        var conflicts = merge.conflictCount();
        var text = new StringBuilder();
        text.append(changes).append((changes == 1) ? " change" : " changes");
        text.append(" · ").append(conflicts).append((conflicts == 1) ? " conflict" : " conflicts");
        text.append(" · ").append((unresolved == 0) ? "all resolved" : unresolved + " unresolved");
        summary.setText(text.toString());
        var modified = !saved || merge.document().isModified();
        setTitle("Merge — " + output.getFileName() + (modified ? " *" : ""));
        oursPane.editor().repaint();
        resultPane.editor().repaint();
        theirsPane.editor().repaint();
        for (var connector : connectors) {
            connector.repaint();
        }
    }

    private List<DiffConnector.Band> bands(Side side) {
        var bands = new ArrayList<DiffConnector.Band>();
        var onLeft = side == Side.OURS;
        for (var i = 0; i < merge.chunks().size(); i++) {
            var chunk = merge.chunks().get(i);
            if (!chunk.changes(side)) {
                continue;
            }
            var status = merge.status(i, side);
            var style = styleOf(chunk, side);
            var dealtWith = (status != MergeResult.Status.PENDING) || merge.isEdited(i);
            var buttons = new ArrayList<DiffConnector.Button>();
            var index = i;
            if ((status == MergeResult.Status.PENDING) || (status == MergeResult.Status.IGNORED)) {
                var appending = (chunk.kind() == MergeChunk.Kind.CONFLICT) && (merge.status(i, side.other()) == MergeResult.Status.APPLIED);
                var what = appending ? "Add after the other side's change" : "Apply this change";
                var toward = onLeft ? Icons.APPLY_RIGHT : Icons.APPLY_LEFT;
                buttons.add(new DiffConnector.Button(onLeft, toward, what, () -> merge.apply(index, side)));
            }
            if (status == MergeResult.Status.PENDING) {
                buttons.add(new DiffConnector.Button(onLeft, Icons.CLOSE, "Ignore this change", () -> merge.ignore(index, side)));
            }
            // The revert button goes at the result's end of one band per chunk: the left band if there is one.
            if (merge.canRevert(i) && (onLeft || !chunk.changes(Side.OURS))) {
                var tooltip = Keymap.withKey("Put back the base text", IdeAction.REVERT_CHANGE);
                buttons.add(new DiffConnector.Button(!onLeft, Icons.REVERT, tooltip, () -> merge.revert(index)));
            }
            var sideStart = chunk.start(side);
            var sideEnd = chunk.end(side);
            var resultStart = merge.resultStart(i);
            var resultEnd = merge.resultEnd(i);
            bands.add(new DiffConnector.Band(
                onLeft ? sideStart : resultStart,
                onLeft ? sideEnd : resultEnd,
                onLeft ? resultStart : sideStart,
                onLeft ? resultEnd : sideEnd,
                dealtWith ? style.faded() : style.background(),
                style.strong(),
                i == current,
                buttons
            ));
        }
        return bands;
    }

    private static DiffStyle styleOf(MergeChunk chunk, Side side) {
        if (chunk.kind() == MergeChunk.Kind.CONFLICT) {
            return DiffStyle.CONFLICT;
        }
        return DiffStyle.of(chunk.baseEnd() - chunk.baseStart(), chunk.end(side) - chunk.start(side));
    }

    /**
     * The style of a chunk in the result: a conflict, or the change of the side that made it.
     */
    private static DiffStyle resultStyleOf(MergeChunk chunk) {
        var side = (chunk.kind() == MergeChunk.Kind.THEIRS) ? Side.THEIRS : Side.OURS;
        return styleOf(chunk, side);
    }

    /**
     * Colours a side's lines by the state of its change in their chunk.
     */
    private final class SideDecorations implements CodeEditor.Decorations {

        private final Side side;

        SideDecorations(Side side) {
            this.side = side;
        }

        @Override
        public Color background(int line) {
            var index = merge.chunkAtSideLine(side, line);
            if ((index < 0) || !merge.chunks().get(index).changes(side)) {
                return null;
            }
            var style = styleOf(merge.chunks().get(index), side);
            var pending = merge.status(index, side) == MergeResult.Status.PENDING;
            return (pending && !merge.isEdited(index)) ? style.background() : style.faded();
        }

        @Override
        public int[] spans(int line) {
            return merge.changedSpans(side, line);
        }

        @Override
        public Color spanColor(int line) {
            var index = merge.chunkAtSideLine(side, line);
            if (index < 0) {
                return DiffStyle.MODIFIED.strong();
            }
            var style = styleOf(merge.chunks().get(index), side);
            var pending = merge.status(index, side) == MergeResult.Status.PENDING;
            return (pending && !merge.isEdited(index)) ? style.strong() : style.fadedStrong();
        }

        @Override
        public Color markerAbove(int line) {
            var index = emptyOnSide.get(side.ordinal()).get(line);
            return (index == null) ? null : styleOf(merge.chunks().get(index), side).strong();
        }
    }

    /**
     * Colours the result's lines: unresolved chunks strongly, resolved ones faintly.
     */
    private final class ResultDecorations implements CodeEditor.Decorations {

        @Override
        public Color background(int line) {
            var index = merge.chunkAtResultLine(line);
            if ((index < 0) || (merge.chunks().get(index).kind() == MergeChunk.Kind.UNCHANGED)) {
                return null;
            }
            var style = resultStyleOf(merge.chunks().get(index));
            return merge.isResolved(index) ? style.faded() : style.background();
        }

        @Override
        public int[] spans(int line) {
            return null;
        }

        @Override
        public Color spanColor(int line) {
            return null;
        }

        @Override
        public Color markerAbove(int line) {
            var index = emptyInResult.get(line);
            return (index == null) ? null : resultStyleOf(merge.chunks().get(index)).strong();
        }
    }
}
