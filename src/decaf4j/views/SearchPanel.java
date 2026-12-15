package decaf4j.views;

import com.google.common.html.HtmlEscapers;
import decaf4j.controllers.SearchController;
import decaf4j.models.FileSearch;
import decaf4j.models.Pos;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

/**
 * Find in Files' and Find Usages' results, below the editor: the files with matches (or usages), each with its lines
 * that have them, the matches marked. Results arrive as the search finds them. Enter or a double-click opens a line at
 * its first match; the next and previous result keys (F4, Shift+F4) go from match to match, through every file, from
 * anywhere in the window. The last searches are kept, to go back to; Search Again runs the chosen one again, and Stop
 * stops one still running. A search that replaces (Replace in Files) shows each match struck out with what replaces it
 * after it, and offers Replace All and Replace Selected (the file or line selected); lines replaced leave the results.
 */
final class SearchPanel extends JPanel {

    /**
     * How many searches are kept.
     */
    static final int HISTORY = 10;

    /**
     * The most characters of a line shown; a longer line is shown around its first match.
     */
    private static final int SHOWN_CHARACTERS = 240;

    /**
     * What the panel asks of the window.
     */
    interface Actions {

        /**
         * Opens a file at a match and selects it.
         */
        void open(Path file, FileSearch.Hit hit);

        /**
         * Runs a search again, into the same results.
         */
        void searchAgain(Results results);

        /**
         * Stops the search running.
         */
        void stop();

        void showMessage(String text);

        /**
         * Replaces matches a replacing search found, all of them when {@code all} (the window asks first); it calls
         * {@link #replaced} when done.
         */
        void replace(Results results, List<FileSearch.FileHits> files, boolean all);
    }

    /**
     * What a search looks for: text in files, or the usages of the declaration named at a place in a file.
     */
    sealed interface Query permits FilesQuery, UsagesQuery {
    }

    value record FilesQuery(SearchController.Request request) implements Query {
    }

    /**
     * The usages of what is named at {@code pos} in {@code file}; {@code name} is the name there.
     */
    value record UsagesQuery(Path file, Pos pos, String name) implements Query {
    }

    /**
     * A file with matches, as a row of the tree.
     */
    value record FileRow(Path file, String name, String folder, int count) {
    }

    /**
     * A line with matches, as a row of the tree.
     */
    value record LineRow(Path file, FileSearch.LineHits line) {
    }

    /**
     * One search and what it has found so far. It is an identity class: it grows as its search runs, and the tree shows
     * its model while it is the one chosen.
     */
    static final class Results {

        private final Query query;
        private final Path root;
        private String label;
        private final DefaultMutableTreeNode top = new DefaultMutableTreeNode();
        private final DefaultTreeModel model = new DefaultTreeModel(top);
        private SearchController.Summary summary;
        private String problem;
        private int matches;
        private int searched;
        private int total;

        /**
         * What replacing last did, to show in place of the search's summary, and whether that was a problem.
         */
        private String note;
        private boolean noteIsProblem;
        private boolean replacing;

        Results(Query query, String label, Path root) {
            this.query = query;
            this.label = label;
            this.root = root;
        }

        Query query() {
            return query;
        }

        /**
         * The command that made it, for messages.
         */
        String title() {
            return (query instanceof UsagesQuery) ? "Find Usages" : "Find in Files";
        }

        /**
         * What it finds, one and many: matches, or usages.
         */
        String noun(int count) {
            if (query instanceof UsagesQuery) {
                return (count == 1) ? "usage" : "usages";
            }
            return (count == 1) ? "match" : "matches";
        }

        boolean isRunning() {
            return (summary == null) && (problem == null);
        }

        /**
         * Tells whether its search replaces what it finds.
         */
        boolean replaces() {
            return (query instanceof FilesQuery(var request)) && (request.replace() != null);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private final Actions actions;
    private final DefaultComboBoxModel<Results> history = new DefaultComboBoxModel<>();
    private final JComboBox<Results> chooser = new JComboBox<>(history);
    private final JLabel summary = new JLabel(" ");
    private final JButton stop;
    private final JButton again;
    private final JButton replaceAll = new JButton("Replace All");
    private final JButton replaceSelected = new JButton("Replace Selected");
    private final JPanel replaceButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
    private final JTree tree = new JTree(new DefaultTreeModel(new DefaultMutableTreeNode()));

    /**
     * Which match of the selected line the next and previous keys are on.
     */
    private int hitIndex;
    private boolean selectingHit;

    SearchPanel(Actions actions) {
        super(new BorderLayout());
        this.actions = actions;
        var header = new JPanel(new BorderLayout());
        header.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        chooser.setPrototypeDisplayValue(null);
        chooser.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                var text = (value == null) ? "No searches yet" : value.toString();
                return super.getListCellRendererComponent(list, text, index, selected, focused);
            }
        });
        chooser.setFocusable(false);
        chooser.addActionListener(_ -> show(chosen()));
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        buttons.add(chooser);
        buttons.add(button(Icons.UP, "Previous result (Shift+F4)", this::previous));
        buttons.add(button(Icons.DOWN, "Next result (F4)", this::next));
        again = button(Icons.REFRESH, "Search again", () -> {
            if (chosen() != null) {
                actions.searchAgain(chosen());
            }
        });
        buttons.add(again);
        stop = button(Icons.STOP, "Stop the search", actions::stop);
        buttons.add(stop);
        header.add(buttons, BorderLayout.WEST);
        summary.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        Theme.follow(summary, () -> summary.setForeground(Theme.hint()));
        header.add(summary, BorderLayout.CENTER);
        replaceAll.setToolTipText("Replaces every match listed, after asking");
        replaceSelected.setToolTipText("Replaces the matches of the file or line selected");
        replaceAll.addActionListener(_ -> replaceAll());
        replaceSelected.addActionListener(_ -> replaceSelected());
        for (var button : List.of(replaceAll, replaceSelected)) {
            button.setFocusable(false);
            replaceButtons.add(button);
        }
        header.add(replaceButtons, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setLargeModel(true);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.setCellRenderer(new Renderer());
        Theme.follow(tree, () -> tree.setRowHeight(tree.getFontMetrics(tree.getFont()).getHeight() + 4));
        tree.addTreeSelectionListener(_ -> {
            if (!selectingHit) {
                hitIndex = 0;
            }
            updateReplaceButtons();
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) {
                    var path = tree.getPathForLocation(event.getX(), event.getY());
                    if ((path != null) && (row(path) instanceof LineRow line)) {
                        actions.open(line.file(), line.line().hits().getFirst());
                    }
                }
            }
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "openResult");
        tree.getActionMap().put("openResult", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                openSelected();
            }
        });
        var scroll = new JScrollPane(tree);
        scroll.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.hint()));
        add(scroll, BorderLayout.CENTER);
        updateHeader();
    }

    private static JButton button(Icon icon, String tooltip, Runnable action) {
        var button = new JButton(icon);
        button.setToolTipText(tooltip);
        button.setFocusable(false);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.addActionListener(_ -> action.run());
        return button;
    }

    /**
     * Starts showing a new search's results, keeping the last {@link #HISTORY} searches.
     */
    Results begin(Query query, String label, Path root) {
        var results = new Results(query, label, root);
        history.insertElementAt(results, 0);
        while (history.getSize() > HISTORY) {
            history.removeElementAt(history.getSize() - 1);
        }
        chooser.setSelectedItem(results);
        show(results);
        return results;
    }

    /**
     * Empties a search's results to run it again.
     */
    void restart(Results results) {
        results.top.removeAllChildren();
        results.model.reload();
        results.summary = null;
        results.problem = null;
        results.matches = 0;
        results.searched = 0;
        results.total = 0;
        results.note = null;
        results.replacing = false;
        chooser.setSelectedItem(results);
        show(results);
    }

    /**
     * Adds files a search found.
     */
    void found(Results results, List<FileSearch.FileHits> files, int searched, int total) {
        results.searched = searched;
        results.total = total;
        for (var hits : files) {
            var relative = results.root.relativize(hits.file());
            var parent = relative.getParent();
            var folder = (parent == null) ? "" : parent.toString().replace('\\', '/');
            var count = hits.count();
            var fileNode = new DefaultMutableTreeNode(new FileRow(hits.file(), relative.getFileName().toString(), folder, count));
            for (var line : hits.lines()) {
                fileNode.add(new DefaultMutableTreeNode(new LineRow(hits.file(), line), false));
            }
            results.matches += count;
            results.model.insertNodeInto(fileNode, results.top, results.top.getChildCount());
            if (results == chosen()) {
                tree.expandPath(new TreePath(fileNode.getPath()));
            }
        }
        if (results == chosen()) {
            updateHeader();
        }
    }

    /**
     * Names a search's results anew, as Find Usages does once javac has said what the name refers to.
     */
    void relabel(Results results, String label) {
        results.label = label;
        chooser.repaint();
    }

    void finished(Results results, SearchController.Summary ended) {
        results.summary = ended;
        if (results == chosen()) {
            updateHeader();
        }
    }

    void failed(Results results, String problem) {
        results.problem = problem;
        if (results == chosen()) {
            updateHeader();
        }
    }

    private Results chosen() {
        return (Results) chooser.getSelectedItem();
    }

    private void show(Results results) {
        if (results == null) {
            tree.setModel(new DefaultTreeModel(new DefaultMutableTreeNode()));
        } else {
            tree.setModel(results.model);
            for (var i = 0; i < results.top.getChildCount(); i++) {
                tree.expandPath(new TreePath(((DefaultMutableTreeNode) results.top.getChildAt(i)).getPath()));
            }
        }
        hitIndex = 0;
        updateHeader();
    }

    private void updateHeader() {
        var results = chosen();
        stop.setEnabled((results != null) && results.isRunning());
        again.setEnabled((results != null) && !results.isRunning() && !results.replacing);
        updateReplaceButtons();
        summary.setForeground(Theme.hint());
        if (results == null) {
            summary.setText("Edit › Find in Files… searches the files of the project");
            return;
        }
        if (results.problem != null) {
            summary.setText(results.problem);
            summary.setForeground(Theme.problem());
            return;
        }
        if (results.replacing) {
            summary.setText("Replacing…");
            return;
        }
        if (results.note != null) {
            summary.setText(results.note);
            summary.setForeground(results.noteIsProblem ? Theme.problem() : Theme.hint());
            return;
        }
        var usages = results.query instanceof UsagesQuery;
        var found = count(results.matches, results.noun(results.matches)) + " in " + count(results.top.getChildCount(), "file", "files");
        var ended = results.summary;
        if (ended == null) {
            if (usages) {
                summary.setText("Finding usages… javac is analysing the files that have the name in them");
                return;
            }
            var progress = (results.total == 0) ? "listing files" : "%,d of %,d files".formatted(results.searched, results.total);
            summary.setText("Searching… " + progress + ": " + found);
            return;
        }
        if (usages) {
            if (ended.stopped()) {
                summary.setText("Find Usages was stopped");
                return;
            }
            var text = (ended.matches() == 0) ? "No usages" : found;
            var analysed = ", javac analysed %,d of %,d Java files (%,d ms)".formatted(ended.searched(), ended.total(), ended.millis());
            summary.setText(text + analysed);
            return;
        }
        var text = new StringBuilder();
        if (ended.matches() == 0) {
            text.append("No matches in ").append(count(ended.searched(), "file", "files"));
        } else {
            text.append(found);
        }
        if (ended.limited()) {
            text.append(", stopped at the first %,d".formatted(SearchController.LIMIT));
        } else if (ended.stopped()) {
            text.append(", stopped after %,d of %,d files".formatted(ended.searched(), ended.total()));
        } else if (ended.matches() > 0) {
            text.append(" of ").append(count(ended.total(), "file", "files")).append(" searched");
        }
        text.append(" (%,d ms)".formatted(ended.millis()));
        summary.setText(text.toString());
    }

    private void updateReplaceButtons() {
        var results = chosen();
        var shown = (results != null) && results.replaces();
        replaceButtons.setVisible(shown);
        var ready = shown && !results.isRunning() && !results.replacing && (results.top.getChildCount() > 0);
        replaceAll.setEnabled(ready);
        var path = tree.getSelectionPath();
        replaceSelected.setEnabled(ready && (path != null));
    }

    /**
     * Replaces every match of the results shown, when they come from a search that replaces and it has ended.
     */
    void replaceAll() {
        replaceAll(chosen());
    }

    /**
     * Replaces every match of a search's results, when it is a search that replaces, it has ended, and it is not
     * replacing already.
     */
    void replaceAll(Results results) {
        if ((results == null) || !results.replaces() || results.isRunning() || results.replacing || (results.top.getChildCount() == 0)) {
            return;
        }
        var files = new ArrayList<FileSearch.FileHits>();
        for (var i = 0; i < results.top.getChildCount(); i++) {
            files.add(fileHits((DefaultMutableTreeNode) results.top.getChildAt(i)));
        }
        actions.replace(results, files, true);
    }

    /**
     * Replaces the matches of the file or line selected.
     */
    void replaceSelected() {
        var results = chosen();
        var path = tree.getSelectionPath();
        if ((results == null) || (path == null) || !replaceSelected.isEnabled()) {
            return;
        }
        var node = (DefaultMutableTreeNode) path.getLastPathComponent();
        var files = switch (node.getUserObject()) {
            case FileRow _ -> List.of(fileHits(node));
            case LineRow line -> List.of(new FileSearch.FileHits(line.file(), List.of(line.line())));
            default -> List.<FileSearch.FileHits>of();
        };
        if (!files.isEmpty()) {
            actions.replace(results, files, false);
        }
    }

    private static FileSearch.FileHits fileHits(DefaultMutableTreeNode fileNode) {
        var file = (FileRow) fileNode.getUserObject();
        var lines = new ArrayList<FileSearch.LineHits>();
        for (var i = 0; i < fileNode.getChildCount(); i++) {
            lines.add(((LineRow) ((DefaultMutableTreeNode) fileNode.getChildAt(i)).getUserObject()).line());
        }
        return new FileSearch.FileHits(file.file(), lines);
    }

    /**
     * Says that replacing has started in a search's results, which can then not be replaced or searched again until
     * it ends.
     */
    void replacing(Results results) {
        results.replacing = true;
        if (results == chosen()) {
            updateHeader();
        }
    }

    /**
     * Takes the lines whose matches were replaced out of a search's results, and says what replacing did: how many
     * matches it replaced in how many files, and the files it could not change, with why.
     */
    void replaced(Results results, List<FileSearch.FileHits> done, List<String> problems) {
        results.replacing = false;
        var count = 0;
        for (var file : done) {
            count += file.count();
            removeLines(results, file);
        }
        var note = new StringBuilder();
        if (!done.isEmpty()) {
            note.append("Replaced ").append(count(count, "match", "matches")).append(" in ").append(count(done.size(), "file", "files"));
        }
        if (!problems.isEmpty()) {
            note.append(note.isEmpty() ? "" : "; ").append(problems.getFirst());
            if (problems.size() > 1) {
                note.append(" (and %,d more)".formatted(problems.size() - 1));
            }
        }
        var left = results.top.getChildCount();
        if (problems.isEmpty() && (left > 0)) {
            note.append("; ").append(count(results.matches, results.noun(results.matches))).append(" left in ")
                .append(count(left, "file", "files"));
        }
        results.note = note.toString();
        results.noteIsProblem = !problems.isEmpty();
        if (results == chosen()) {
            updateHeader();
        }
    }

    private static void removeLines(Results results, FileSearch.FileHits replaced) {
        for (var i = 0; i < results.top.getChildCount(); i++) {
            var fileNode = (DefaultMutableTreeNode) results.top.getChildAt(i);
            var file = (FileRow) fileNode.getUserObject();
            if (!file.file().equals(replaced.file())) {
                continue;
            }
            for (var line : replaced.lines()) {
                for (var j = fileNode.getChildCount() - 1; j >= 0; j--) {
                    var lineNode = (DefaultMutableTreeNode) fileNode.getChildAt(j);
                    if (((LineRow) lineNode.getUserObject()).line().line() == line.line()) {
                        results.model.removeNodeFromParent(lineNode);
                    }
                }
            }
            var count = file.count() - replaced.count();
            results.matches -= replaced.count();
            if (fileNode.getChildCount() == 0) {
                results.model.removeNodeFromParent(fileNode);
            } else {
                fileNode.setUserObject(new FileRow(file.file(), file.name(), file.folder(), count));
                results.model.nodeChanged(fileNode);
            }
            return;
        }
    }

    private static String count(int count, String one, String many) {
        return "%,d %s".formatted(count, (count == 1) ? one : many);
    }

    private static String count(int count, String noun) {
        return "%,d %s".formatted(count, noun);
    }

    private static Object row(TreePath path) {
        return ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
    }

    /**
     * Opens the selected line at the match the keys are on, or a file at its first match.
     */
    void openSelected() {
        var path = tree.getSelectionPath();
        if (path == null) {
            return;
        }
        var node = (DefaultMutableTreeNode) path.getLastPathComponent();
        if (node.getUserObject() instanceof FileRow) {
            node = (DefaultMutableTreeNode) node.getFirstChild();
            hitIndex = 0;
        }
        if (node.getUserObject() instanceof LineRow line) {
            var hits = line.line().hits();
            actions.open(line.file(), hits.get(Math.min(hitIndex, hits.size() - 1)));
        }
    }

    /**
     * Goes to the next match of the results shown, after the one selected, going round after the last.
     */
    void next() {
        go(true);
    }

    /**
     * Goes to the match before the one selected, going round before the first.
     */
    void previous() {
        go(false);
    }

    private void go(boolean forward) {
        var lines = lineNodes();
        if (lines.isEmpty()) {
            actions.showMessage((chosen() == null) ? "Find in Files has found nothing yet" : "There are no results to go to");
            return;
        }
        var selected = tree.getSelectionPath();
        var current = (selected == null) ? null : (DefaultMutableTreeNode) selected.getLastPathComponent();
        var index = lines.indexOf(current);
        if ((index < 0) && (current != null) && (current.getUserObject() instanceof FileRow)) {
            // From a file, the next result is its first match, the one before is the last match before the file.
            index = lines.indexOf((DefaultMutableTreeNode) current.getFirstChild());
            hitIndex = 0;
            if (forward) {
                choose(lines.get(index), 0);
                return;
            }
            current = lines.get(index);
        }
        if (index < 0) {
            index = forward ? 0 : (lines.size() - 1);
            choose(lines.get(index), forward ? 0 : (hits(lines.get(index)) - 1));
            return;
        }
        var hit = hitIndex;
        var wrapped = false;
        if (forward && ((hit + 1) < hits(current))) {
            hit++;
        } else if (!forward && (hit > 0)) {
            hit--;
        } else {
            index += forward ? 1 : -1;
            wrapped = (index < 0) || (index >= lines.size());
            index = Math.floorMod(index, lines.size());
            hit = forward ? 0 : (hits(lines.get(index)) - 1);
        }
        choose(lines.get(index), hit);
        if (wrapped) {
            actions.showMessage(chosen().title() + ": went round to the " + (forward ? "first" : "last") + " result");
        }
    }

    private void choose(DefaultMutableTreeNode node, int hit) {
        var path = new TreePath(node.getPath());
        selectingHit = true;
        try {
            tree.expandPath(path.getParentPath());
            tree.setSelectionPath(path);
            tree.scrollPathToVisible(path);
            hitIndex = hit;
        } finally {
            selectingHit = false;
        }
        var line = (LineRow) node.getUserObject();
        actions.open(line.file(), line.line().hits().get(hit));
    }

    private static int hits(DefaultMutableTreeNode node) {
        return ((LineRow) node.getUserObject()).line().hits().size();
    }

    private List<DefaultMutableTreeNode> lineNodes() {
        var lines = new ArrayList<DefaultMutableTreeNode>();
        var results = chosen();
        if (results == null) {
            return lines;
        }
        for (var i = 0; i < results.top.getChildCount(); i++) {
            var file = (DefaultMutableTreeNode) results.top.getChildAt(i);
            for (var j = 0; j < file.getChildCount(); j++) {
                lines.add((DefaultMutableTreeNode) file.getChildAt(j));
            }
        }
        return lines;
    }

    /**
     * A line as the tree shows it, in HTML: its number, then its text without its indentation, the matches marked; a
     * long line is cut to the part around its first match.
     */
    static String html(LineRow row, Color numberColor, Color matchColor) {
        return html(row, numberColor, matchColor, matchColor);
    }

    /**
     * A line as {@link #html(LineRow, Color, Color)} shows it; when its matches are replaced, each is struck out and
     * followed by what replaces it, on {@code replacementColor}.
     */
    static String html(LineRow row, Color numberColor, Color matchColor, Color replacementColor) {
        var line = row.line();
        var text = line.text();
        var from = 0;
        while ((from < text.length()) && Character.isWhitespace(text.charAt(from))) {
            from++;
        }
        var firstHit = line.hits().getFirst().start().column();
        from = Math.min(from, firstHit);
        var indentation = from;
        if ((firstHit - from) > (SHOWN_CHARACTERS / 2)) {
            from = firstHit - (SHOWN_CHARACTERS / 4);
        }
        var to = Math.min(text.length(), from + SHOWN_CHARACTERS);
        var html = new StringBuilder("<html><font color='").append(hex(numberColor)).append("'>")
            .append(line.line() + 1).append("</font>&nbsp;&nbsp;");
        if (from > indentation) {
            html.append("…");
        }
        var at = from;
        for (var i = 0; i < line.hits().size(); i++) {
            var hit = line.hits().get(i);
            var start = Math.clamp(hit.start().column(), at, to);
            var end = (hit.end().line() == line.line()) ? Math.clamp(hit.end().column(), start, to) : to;
            html.append(escape(text.substring(at, start)));
            var replacement = line.replacement(i);
            html.append("<span style='background-color: ").append(hex(matchColor)).append("'>");
            if (replacement == null) {
                html.append(escape(text.substring(start, end))).append("</span>");
            } else {
                html.append("<strike>").append(escape(text.substring(start, end))).append("</strike></span>");
                html.append("<span style='background-color: ").append(hex(replacementColor)).append("'>")
                    .append(escape(replacement.replace("\r\n", "⏎").replace('\n', '⏎'))).append("</span>");
            }
            at = end;
        }
        html.append(escape(text.substring(at, to)));
        if (to < text.length()) {
            html.append("…");
        }
        return html.append("</html>").toString();
    }

    static String hex(Color color) {
        return "#%06x".formatted(color.getRGB() & 0xFFFFFF);
    }

    /**
     * Text as HTML that keeps its spaces, a tab as four of them.
     */
    static String escape(String text) {
        return HtmlEscapers.htmlEscaper().escape(text).replace(" ", "&nbsp;").replace("\t", "&nbsp;&nbsp;&nbsp;&nbsp;");
    }

    private final class Renderer extends DefaultTreeCellRenderer {

        @Override
        public Component getTreeCellRendererComponent(JTree tree,
                                                      Object value,
                                                      boolean selected,
                                                      boolean expanded,
                                                      boolean leaf,
                                                      int row,
                                                      boolean focused) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, focused);
            setIcon(null);
            var shown = ((DefaultMutableTreeNode) value).getUserObject();
            switch (shown) {
                case FileRow file -> {
                    var folder = file.folder().isEmpty() ? "" : "&nbsp;&nbsp;" + escape(file.folder());
                    var noun = (chosen() == null) ? "matches" : chosen().noun(file.count());
                    setText("<html><b>" + escape(file.name()) + "</b><font color='" + hex(Theme.hint()) + "'>" + folder
                        + "&nbsp;&nbsp;" + count(file.count(), noun) + "</font></html>");
                }
                case LineRow line -> setText(html(line, Theme.hint(), Theme.color(Key.SEARCH_MATCH), Theme.color(Key.INSERTED_STRONG)));
                case null, default -> setText("");
            }
            return this;
        }
    }

    JTree tree() {
        return tree;
    }

    String summary() {
        return summary.getText();
    }

    JComboBox<Results> chooser() {
        return chooser;
    }

    JButton againButton() {
        return again;
    }

    /**
     * The tree's rows as text, files as {@code name folder count} and lines as {@code number: text}, for tests.
     */
    List<String> rows() {
        var rows = new ArrayList<String>();
        for (var i = 0; i < tree.getRowCount(); i++) {
            switch (row(tree.getPathForRow(i))) {
                case FileRow file -> rows.add(file.name() + " " + file.folder() + " " + file.count());
                case LineRow line -> rows.add((line.line().line() + 1) + ": " + line.line().text().strip() + preview(line.line()));
                default -> rows.add("?");
            }
        }
        return rows;
    }

    /**
     * What a line becomes when its matches are replaced, as {@code " → text"}, or nothing when the search only finds;
     * a match that runs on to a later line is replaced up to the end of this one.
     */
    private static String preview(FileSearch.LineHits line) {
        if (line.replacements().isEmpty()) {
            return "";
        }
        var text = line.text();
        var result = new StringBuilder();
        var at = 0;
        for (var i = 0; i < line.hits().size(); i++) {
            var hit = line.hits().get(i);
            var end = (hit.end().line() == line.line()) ? hit.end().column() : text.length();
            result.append(text, at, hit.start().column()).append(line.replacement(i));
            at = end;
        }
        return " → " + result.append(text.substring(at)).toString().strip();
    }

    JButton replaceAllButton() {
        return replaceAll;
    }

    JButton replaceSelectedButton() {
        return replaceSelected;
    }

    /**
     * The selected row's text as {@link #rows} gives it, and the match the keys are on, for tests.
     */
    String selectedRow() {
        var path = tree.getSelectionPath();
        if ((path == null) || !(row(path) instanceof LineRow line)) {
            return null;
        }
        return (line.line().line() + 1) + ": " + line.line().text().strip() + " #" + hitIndex;
    }
}
