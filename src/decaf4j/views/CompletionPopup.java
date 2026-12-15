package decaf4j.views;

import decaf4j.analysis.Completion;
import decaf4j.models.Pos;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.SwingUtilities;

/**
 * Code completion's list, below the name being typed in an editor: what fits there, filtered and ordered by what has
 * been typed of the name (names that start with it, then those it starts the words of), each with a letter for its
 * kind, its label (a method with its parameters) and its type or package. The editor keeps the keyboard: it hands the
 * list Up, Down, Page Up and Page Down, and Enter or Tab to accept. A double-click accepts too.
 *
 * <p>Identity class: it is the list on screen, and changes as the name is typed.
 */
final class CompletionPopup {

    private static final int VISIBLE_ROWS = 10;
    private static final int MAX_WIDTH = 720;

    /**
     * One row: {@code completion} as javac or the class index gave it, and {@code importText}, when it imports a class,
     * the text to insert for its import.
     */
    value record Item(Completion completion, String importText) {
    }

    /**
     * A row as filtered: how well it matched what has been typed.
     */
    private value record Shown(Item item, int match) {
    }

    private final CodeEditor editor;
    private final DefaultListModel<Item> model = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(model);
    private final JScrollPane scroll = new JScrollPane(list);
    private final Runnable accept;
    private Popup popup;
    private List<Item> items = List.of();
    private Pos start;
    private int importLine;

    CompletionPopup(CodeEditor editor, Runnable accept) {
        this.editor = editor;
        this.accept = accept;
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFocusable(false);
        list.setCellRenderer(new Renderer());
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                var index = list.locationToIndex(event.getPoint());
                if (index >= 0) {
                    list.setSelectedIndex(index);
                    if (event.getClickCount() == 2) {
                        accept.run();
                    }
                }
            }
        });
        scroll.setFocusable(false);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    }

    /**
     * Shows the completions for the name that starts at {@code start}, filtered by {@code typed}, what has been typed
     * of it; an import goes before line {@code importLine}. Returns false, showing nothing, when none matches.
     */
    boolean show(Pos start, List<Item> completions, int importLine, String typed) {
        this.start = start;
        this.importLine = importLine;
        items = List.copyOf(completions);
        return filter(typed);
    }

    /**
     * Shows only the completions that match {@code typed}, best first; hides the list when none does.
     */
    boolean filter(String typed) {
        var shown = new ArrayList<Shown>();
        for (var item : items) {
            var match = Completion.match(item.completion().name(), typed);
            if (match >= 0) {
                shown.add(new Shown(item, match));
            }
        }
        if (shown.isEmpty()) {
            hide();
            return false;
        }
        shown.sort(Comparator.comparingInt(Shown::match)
            .thenComparingInt(each -> each.item().completion().rank())
            .thenComparing(each -> each.item().completion().name(), String.CASE_INSENSITIVE_ORDER)
            .thenComparing(each -> each.item().completion().label()));
        var selected = selected();
        model.clear();
        var all = new ArrayList<Item>();
        for (var each : shown) {
            all.add(each.item());
        }
        model.addAll(all);
        var index = (selected == null) ? 0 : Math.max(0, all.indexOf(selected));
        list.setSelectedIndex(index);
        list.ensureIndexIsVisible(index);
        place();
        return true;
    }

    private void place() {
        list.setFont(editor.getFont());
        list.setVisibleRowCount(Math.min(VISIBLE_ROWS, model.size()));
        scroll.setPreferredSize(null);
        var preferred = scroll.getPreferredSize();
        var width = Math.clamp(preferred.width + scroll.getVerticalScrollBar().getPreferredSize().width, 320, MAX_WIDTH);
        scroll.setPreferredSize(new Dimension(width, preferred.height));
        scroll.setBorder(BorderFactory.createLineBorder(Theme.color(Key.LINE_NUMBER)));
        var point = editor.pointBelow(start);
        point.x -= Math.round(editor.advance() * 2);
        SwingUtilities.convertPointToScreen(point, editor);
        if (popup != null) {
            popup.hide();
        }
        popup = PopupFactory.getSharedInstance().getPopup(editor, scroll, point.x, point.y);
        popup.show();
    }

    void hide() {
        if (popup != null) {
            popup.hide();
            popup = null;
        }
    }

    boolean isShowing() {
        return popup != null;
    }

    /**
     * Moves the selection by {@code rows}, going round at either end for a single step.
     */
    void move(int rows) {
        var size = model.size();
        if (size == 0) {
            return;
        }
        var index = list.getSelectedIndex() + rows;
        if (Math.abs(rows) == 1) {
            index = Math.floorMod(index, size);
        } else {
            index = Math.clamp(index, 0, size - 1);
        }
        list.setSelectedIndex(index);
        list.ensureIndexIsVisible(index);
    }

    /**
     * How many rows Page Up and Page Down move.
     */
    int page() {
        return Math.max(1, list.getVisibleRowCount() - 1);
    }

    Item selected() {
        return list.getSelectedValue();
    }

    Pos start() {
        return start;
    }

    int importLine() {
        return importLine;
    }

    /**
     * What the list shows, on screen while it is shown, for tests to paint.
     */
    JComponent view() {
        return scroll;
    }

    /**
     * The rows shown, as their labels, for tests.
     */
    List<String> labels() {
        var labels = new ArrayList<String>();
        for (var i = 0; i < model.size(); i++) {
            labels.add(model.get(i).completion().label());
        }
        return labels;
    }

    private final class Renderer extends JPanel implements ListCellRenderer<Item> {

        private final JLabel kind = new JLabel();
        private final JLabel label = new JLabel();
        private final JLabel detail = new JLabel();

        Renderer() {
            super(new BorderLayout(8, 0));
            setBorder(BorderFactory.createEmptyBorder(1, 6, 1, 8));
            var left = new JPanel(new BorderLayout(6, 0));
            left.setOpaque(false);
            left.add(kind, BorderLayout.WEST);
            left.add(label, BorderLayout.CENTER);
            add(left, BorderLayout.CENTER);
            add(detail, BorderLayout.EAST);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Item> source,
                                                      Item value,
                                                      int index,
                                                      boolean selected,
                                                      boolean focused) {
            var completion = value.completion();
            var font = editor.getFont();
            kind.setFont(font);
            label.setFont(font);
            detail.setFont(font);
            kind.setText(completion.kind().letter());
            kind.setForeground(kindColor(completion.kind()));
            label.setText(completion.label());
            label.setForeground(Theme.color(Key.TEXT));
            var where = completion.detail();
            if (value.importText() != null) {
                where = where + " (import)";
            }
            detail.setText(where);
            detail.setForeground(Theme.hint());
            setBackground(selected ? Theme.color(Key.SELECTION) : Theme.color(Key.CURRENT_LINE));
            return this;
        }

        /**
         * The kind's letter in the colour the editor gives such names.
         */
        private static Color kindColor(Completion.Kind kind) {
            return switch (kind) {
                case METHOD -> Theme.color(Key.METHOD);
                case FIELD, LOCAL -> Theme.color(Key.NUMBER);
                case TYPE -> Theme.color(Key.TYPE);
                case KEYWORD -> Theme.color(Key.KEYWORD);
                case PACKAGE -> Theme.hint();
            };
        }
    }
}
