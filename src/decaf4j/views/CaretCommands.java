package decaf4j.views;

import decaf4j.analysis.JavaRanges;
import decaf4j.analysis.StatementMover;
import decaf4j.models.Document;
import decaf4j.models.LineComments;
import decaf4j.models.LiveTemplate;
import decaf4j.models.Pos;
import decaf4j.models.Selection;
import decaf4j.syntax.Highlighter;
import decaf4j.syntax.Language;
import decaf4j.syntax.Lexer;
import decaf4j.syntax.SelectionRanges;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;

/**
 * The editor's commands on whole lines, on several carets and on code around the caret, as IntelliJ IDEA's: duplicating,
 * deleting, moving and joining lines, moving statements, extending the selection, carets at the next occurrences and at
 * lines' ends, live templates and Surround With. Each works at every caret. Identity class: it remembers what the
 * selection was before it was extended.
 */
final class CaretCommands {

    /**
     * The lines from {@code first} to {@code last}, those a caret is on or a selection covers.
     */
    private value record Lines(int first, int last) {
    }

    private final CodeEditor editor;
    private final Document document;
    private final Highlighter highlighter;

    /**
     * The selections Extend Selection went through, to shrink back through, while the last is the selection still.
     */
    private final List<List<Selection>> widened = new ArrayList<>();

    /**
     * The word Select Next Occurrence selected first, so that it goes on by whole words.
     */
    private Selection word;
    private JavaRanges ranges;
    private int rangesVersion = -1;
    private JPopupMenu popup;

    CaretCommands(CodeEditor editor, Highlighter highlighter) {
        this.editor = editor;
        this.highlighter = highlighter;
        document = editor.document();
    }

    /**
     * The popup shown last, for tests.
     */
    JPopupMenu popup() {
        return popup;
    }

    // Lines

    private static Lines linesOf(Selection selection) {
        var first = selection.start().line();
        var last = selection.end().line();
        if ((last > first) && (selection.end().column() == 0)) {
            last--;
        }
        return new Lines(first, last);
    }

    /**
     * The lines of every caret, from the first down, those that touch or follow one another together.
     */
    private List<Lines> blocks() {
        var blocks = new ArrayList<Lines>();
        var sorted = editor.selections().stream()
            .map(CaretCommands::linesOf)
            .sorted(Comparator.comparingInt(Lines::first))
            .toList();
        for (var lines : sorted) {
            if (!blocks.isEmpty() && (lines.first() <= blocks.getLast().last() + 1)) {
                var previous = blocks.removeLast();
                blocks.add(new Lines(previous.first(), Math.max(previous.last(), lines.last())));
            } else {
                blocks.add(lines);
            }
        }
        return blocks;
    }

    private Pos lineEnd(int line) {
        return new Pos(line, document.line(line).length());
    }

    /**
     * Duplicate Line or Selection: what is selected again after it, and selected; with nothing selected the line again below
     * it, the caret going to it.
     */
    void duplicate() {
        if (!editor.isEditable()) {
            return;
        }
        var selections = editor.selections();
        var changes = new ArrayList<Document.Change>();
        for (var each : selections) {
            var at = each.isEmpty() ? lineEnd(each.caret().line()) : each.end();
            var text = each.isEmpty() ? "\n" + document.line(each.caret().line()) : document.text(each.start(), each.end());
            changes.add(new Document.Change(at, at, text));
        }
        var ends = document.replaceEach(selections, changes, false);
        var after = new ArrayList<Selection>();
        for (var i = 0; i < selections.size(); i++) {
            var was = selections.get(i);
            var end = ends.get(i).caret();
            if (was.isEmpty()) {
                after.add(Selection.at(new Pos(end.line(), was.caret().column())));
            } else {
                var text = changes.get(i).text();
                var lines = (int) text.chars().filter(c -> c == '\n').count();
                var column = (lines == 0) ? end.column() - text.length() : was.end().column();
                after.add(new Selection(new Pos(end.line() - lines, column), end));
            }
        }
        editor.setSelections(after);
    }

    void deleteLines() {
        if (!editor.isEditable()) {
            return;
        }
        var carets = new ArrayList<Selection>();
        var changes = new ArrayList<Document.Change>();
        for (var block : blocks()) {
            Pos start;
            Pos end;
            if (block.last() + 1 < document.lineCount()) {
                start = new Pos(block.first(), 0);
                end = new Pos(block.last() + 1, 0);
            } else {
                start = (block.first() == 0) ? new Pos(0, 0) : lineEnd(block.first() - 1);
                end = lineEnd(block.last());
            }
            changes.add(new Document.Change(start, end, ""));
            carets.add(Selection.at(new Pos(block.first(), editor.caret().column())));
        }
        var columns = carets.stream().map(each -> each.caret().column()).toList();
        var ends = document.replaceEach(carets, changes, false);
        var after = new ArrayList<Selection>();
        for (var i = 0; i < ends.size(); i++) {
            // The caret keeps its column on the line that is there now.
            after.add(Selection.at(document.clamp(new Pos(ends.get(i).caret().line(), columns.get(i)))));
        }
        editor.setSelections(after);
    }

    /**
     * Moves the lines of every caret past the line above or below, unless one is at the edge of the file.
     */
    void moveLines(boolean down) {
        if (!editor.isEditable()) {
            return;
        }
        var changes = new ArrayList<Document.Change>();
        var blocks = blocks();
        for (var block : blocks) {
            var neighbour = down ? block.last() + 1 : block.first() - 1;
            if ((neighbour < 0) || (neighbour >= document.lineCount())) {
                return;
            }
            var moved = String.join("\n", document.lines().subList(block.first(), block.last() + 1));
            var other = document.line(neighbour);
            var text = down ? other + "\n" + moved : moved + "\n" + other;
            var start = new Pos(Math.min(block.first(), neighbour), 0);
            changes.add(new Document.Change(start, lineEnd(Math.max(block.last(), neighbour)), text));
        }
        var by = down ? 1 : -1;
        var after = editor.selections().stream().map(each -> shifted(each, by, 0)).toList();
        document.replaceAll(changes, editor.caret());
        editor.setSelections(after);
    }

    private static Selection shifted(Selection selection, int lines, int columns) {
        return new Selection(shifted(selection.anchor(), lines, columns), shifted(selection.caret(), lines, columns));
    }

    private static Pos shifted(Pos pos, int lines, int columns) {
        return new Pos(pos.line() + lines, Math.max(0, pos.column() + columns));
    }

    /**
     * Moves the statements or members the caret or the selection is in up or down; lines, in other languages.
     */
    void moveStatement(boolean down) {
        if (highlighter.language() != Language.JAVA) {
            moveLines(down);
            return;
        }
        if (!editor.isEditable()) {
            return;
        }
        var selection = editor.selections().getFirst();
        var lines = linesOf(selection);
        var move = StatementMover.move(document.lines(), ranges(), lines.first(), lines.last(), down);
        if (move == null) {
            editor.showMessage("There is nowhere to move it " + (down ? "down" : "up") + " to");
            return;
        }
        document.replace(new Pos(move.first(), 0), lineEnd(move.last()), move.text(), editor.caret());
        editor.setSelections(List.of(shifted(selection, move.by(), move.columns())));
    }

    /**
     * Joins a line with the next, or the lines selected, one space between them; a comment's marker goes when both are.
     */
    void joinLines() {
        if (!editor.isEditable()) {
            return;
        }
        var changes = new ArrayList<Document.Change>();
        for (var block : blocks()) {
            var last = Math.max(block.first() + 1, block.last());
            for (var line = block.first(); (line < last) && (line + 1 < document.lineCount()); line++) {
                var text = document.line(line).stripTrailing();
                var next = document.line(line + 1);
                var from = next.length() - next.stripLeading().length();
                var marker = highlighter.language().lineComment();
                if ((marker != null) && text.strip().startsWith(marker) && next.startsWith(marker, from)) {
                    from += marker.length();
                    while ((from < next.length()) && (next.charAt(from) == ' ')) {
                        from++;
                    }
                }
                var rest = next.substring(from);
                var apart = !text.isBlank() && !rest.isBlank() && !text.endsWith("(") && !rest.startsWith(")") && !rest.startsWith(".");
                changes.add(new Document.Change(new Pos(line, text.length()), new Pos(line + 1, from), apart ? " " : ""));
            }
        }
        if (changes.isEmpty()) {
            return;
        }
        var after = new ArrayList<Selection>();
        for (var each : editor.selections()) {
            if (each.isEmpty()) {
                // Where the lines meet, before the space.
                var line = each.caret().line();
                var met = new Pos(line, document.line(line).stripTrailing().length());
                after.add(Selection.at(Document.movedBy(changes, met)));
            } else {
                after.add(new Selection(Document.movedBy(changes, each.anchor()), Document.movedBy(changes, each.caret())));
            }
        }
        document.replaceAll(changes, editor.caret());
        editor.setSelections(after);
    }

    /**
     * Comments or uncomments the lines of every caret, as one: when all are commented, the comments come off.
     */
    void toggleLineComments(String marker) {
        var blocks = blocks();
        var lines = new ArrayList<String>();
        var at = new ArrayList<Integer>();
        for (var block : blocks) {
            for (var line = block.first(); line <= block.last(); line++) {
                lines.add(document.line(line));
                at.add(line);
            }
        }
        var toggled = LineComments.toggle(lines, marker);
        var changes = new ArrayList<Document.Change>();
        for (var i = 0; i < at.size(); i++) {
            changes.add(new Document.Change(new Pos(at.get(i), 0), lineEnd(at.get(i)), toggled.lines().get(i)));
        }
        var after = new ArrayList<Selection>();
        for (var each : editor.selections()) {
            after.add(new Selection(moved(toggled, at, each.anchor()), moved(toggled, at, each.caret())));
        }
        document.replaceAll(changes, editor.caret());
        editor.setSelections(after);
    }

    private static Pos moved(LineComments.Toggled toggled, List<Integer> lines, Pos pos) {
        var index = lines.indexOf(pos.line());
        return (index < 0) ? pos : new Pos(pos.line(), toggled.column(index, pos.column()));
    }

    /**
     * Indents the lines of every caret, or takes a level off.
     */
    void indentLines(int direction) {
        var changes = new ArrayList<Document.Change>();
        for (var block : blocks()) {
            for (var line = block.first(); line <= block.last(); line++) {
                var was = document.line(line);
                var indented = CodeEditor.indented(was, direction);
                var added = indented.length() - was.length();
                if (added > 0) {
                    changes.add(new Document.Change(new Pos(line, 0), new Pos(line, 0), " ".repeat(added)));
                } else if (added < 0) {
                    changes.add(new Document.Change(new Pos(line, 0), new Pos(line, -added), ""));
                }
            }
        }
        var after = editor.selections().stream()
            .map(each -> new Selection(Document.movedBy(changes, each.anchor()), Document.movedBy(changes, each.caret())))
            .toList();
        document.replaceAll(changes, editor.caret());
        editor.setSelections(after);
    }

    // Selections

    private JavaRanges ranges() {
        if (rangesVersion != document.version()) {
            ranges = JavaRanges.of(String.join("\n", document.lines()));
            rangesVersion = document.version();
        }
        return ranges;
    }

    /**
     * Extends every selection to the next larger piece of code around it: the word, the expression, the statement, the
     * block, and so on up to the file.
     */
    void extendSelection() {
        var selections = editor.selections();
        if (widened.isEmpty() || !widened.getLast().equals(selections)) {
            widened.clear();
            widened.add(selections);
        }
        var isJava = highlighter.language() == Language.JAVA;
        var parts = new ArrayList<Selection>();
        if (isJava) {
            for (var part : ranges().parts()) {
                parts.add(new Selection(part.start(), part.end()));
            }
        }
        var larger = new ArrayList<Selection>();
        for (var each : selections) {
            var around = SelectionRanges.around(highlighter, document, each, !isJava);
            around.addAll(parts);
            larger.add(SelectionRanges.next(each, around, document));
        }
        editor.setSelections(larger);
        widened.add(editor.selections());
    }

    /**
     * Shrinks the selection back to what it was before it was extended.
     */
    void shrinkSelection() {
        if ((widened.size() > 1) && widened.getLast().equals(editor.selections())) {
            widened.removeLast();
            editor.setSelections(widened.getLast());
            return;
        }
        var selections = editor.selections();
        if (selections.stream().anyMatch(each -> !each.isEmpty())) {
            editor.setSelections(selections.stream().map(each -> Selection.at(each.caret())).toList());
        }
    }

    /**
     * Selects the word at the caret, or, with something selected, adds a caret that selects the next place it is at, going
     * round after the last.
     */
    void selectNextOccurrence() {
        var selections = editor.selections();
        if (selections.stream().anyMatch(Selection::isEmpty)) {
            selectWords(selections);
            return;
        }
        var primary = selections.getFirst();
        var text = document.text(primary.start(), primary.end());
        var all = occurrences(text, wholeWords(selections));
        var from = all.stream().filter(each -> !each.start().isBefore(primary.end())).toList();
        var ordered = new ArrayList<>(from);
        all.stream().filter(each -> each.start().isBefore(primary.end())).forEach(ordered::add);
        for (var next : ordered) {
            if (selections.stream().noneMatch(each -> each.start().equals(next.start()))) {
                var more = new ArrayList<Selection>();
                more.add(next);
                more.addAll(selections);
                editor.setSelections(more);
                return;
            }
        }
        editor.showMessage("There are no more places “" + shortened(text) + "” is at");
    }

    private static String shortened(String text) {
        var line = text.strip().replaceAll("\\s+", " ");
        return (line.length() > 40) ? line.substring(0, 39) + "…" : line;
    }

    private void selectWords(List<Selection> selections) {
        var words = new ArrayList<Selection>();
        for (var each : selections) {
            words.add(each.isEmpty() ? wordAt(each.caret()) : each);
        }
        editor.setSelections(words);
        var selected = editor.selections().getFirst();
        word = selected.isEmpty() ? null : selected;
        if (selected.isEmpty()) {
            editor.showMessage("There is no word at the caret");
        }
    }

    private Selection wordAt(Pos caret) {
        var text = document.line(caret.line());
        var start = caret.column();
        var end = start;
        while ((start > 0) && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        while ((end < text.length()) && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        return new Selection(new Pos(caret.line(), start), new Pos(caret.line(), end));
    }

    /**
     * Whether occurrences are looked for by whole words: when the first was selected as the word at the caret.
     */
    private boolean wholeWords(List<Selection> selections) {
        if ((word != null) && !selections.contains(word)) {
            word = null;
        }
        return word != null;
    }

    private List<Selection> occurrences(String text, boolean wholeWords) {
        var found = new ArrayList<Selection>();
        var content = String.join("\n", document.lines());
        var line = 0;
        var lineStart = 0;
        for (var at = content.indexOf(text); at >= 0; at = content.indexOf(text, at + text.length())) {
            var end = at + text.length();
            var isWord = ((at == 0) || !Character.isJavaIdentifierPart(content.charAt(at - 1))) &&
                ((end == content.length()) || !Character.isJavaIdentifierPart(content.charAt(end)));
            if (wholeWords && !isWord) {
                continue;
            }
            while (lineStart + document.line(line).length() < at) {
                lineStart += document.line(line).length() + 1;
                line++;
            }
            var start = new Pos(line, at - lineStart);
            var breaks = (int) text.chars().filter(c -> c == '\n').count();
            var column = (breaks == 0) ? start.column() + text.length() : text.length() - text.lastIndexOf('\n') - 1;
            found.add(new Selection(start, new Pos(line + breaks, column)));
        }
        return found;
    }

    /**
     * Takes the caret added last away; the only one's selection, when there is no other.
     */
    void unselectOccurrence() {
        var selections = editor.selections();
        if (selections.size() == 1) {
            editor.setSelections(List.of(Selection.at(selections.getFirst().caret())));
            return;
        }
        editor.setSelections(selections.subList(1, selections.size()));
    }

    void selectAllOccurrences() {
        var selections = editor.selections();
        if (selections.getFirst().isEmpty()) {
            selectWords(selections);
            selections = editor.selections();
            if (selections.getFirst().isEmpty()) {
                return;
            }
        }
        var primary = selections.getFirst();
        var all = new ArrayList<>(occurrences(document.text(primary.start(), primary.end()), wholeWords(selections)));
        all.sort(Comparator.comparing((Selection each) -> !each.start().equals(primary.start())));
        editor.setSelections(all);
    }

    /**
     * A caret at the end of each line selected.
     */
    void caretPerLine() {
        var carets = new ArrayList<Selection>();
        for (var each : editor.selections()) {
            var lines = linesOf(each);
            for (var line = lines.first(); line <= lines.last(); line++) {
                carets.add(Selection.at(lineEnd(line)));
            }
        }
        editor.setSelections(carets.reversed());
    }

    // Templates

    /**
     * Puts in the live template whose abbreviation is before the caret; returns whether there is one.
     */
    boolean expandTemplate() {
        if (!editor.isEditable() || (highlighter.language() != Language.JAVA)) {
            return false;
        }
        var selections = editor.selections();
        if ((selections.size() != 1) || !selections.getFirst().isEmpty()) {
            return false;
        }
        var from = abbreviationStart(editor.caret());
        var typed = document.text(from, editor.caret());
        for (var template : LiveTemplate.JAVA) {
            if (template.abbreviation().equals(typed) && isCode(from)) {
                insert(template, from, editor.caret(), "");
                return true;
            }
        }
        return false;
    }

    private Pos abbreviationStart(Pos caret) {
        var text = document.line(caret.line());
        var start = caret.column();
        while ((start > 0) && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        return new Pos(caret.line(), start);
    }

    /**
     * Whether a statement or an expression may start at a position: not in a string or a comment, nor after a dot.
     */
    private boolean isCode(Pos pos) {
        var tokens = highlighter.tokens(pos.line());
        for (var i = 0; i < tokens.length; i += 3) {
            if ((tokens[i] <= pos.column()) && (pos.column() < tokens[i + 1])) {
                var style = tokens[i + 2];
                if ((style == Lexer.STRING) || (style == Lexer.COMMENT) || (style == Lexer.DOC_COMMENT)) {
                    return false;
                }
            }
        }
        return !document.line(pos.line()).substring(0, pos.column()).stripTrailing().endsWith(".");
    }

    private void insert(LiveTemplate template, Pos from, Pos to, String selection) {
        var line = document.line(from.line());
        var indent = line.substring(0, Math.min(from.column(), line.length() - line.stripLeading().length()));
        var before = document.text(new Pos(0, 0), new Pos(from.line(), 0)) + indent;
        editor.fillIn(from, to, template.fill(indent, selection, before));
    }

    /**
     * Insert Live Template: a popup of those that start with what is before the caret, or, when that is one's
     * abbreviation, the template itself.
     */
    void chooseTemplate() {
        if (highlighter.language() != Language.JAVA) {
            editor.showMessage("Live templates are for Java files");
            return;
        }
        if (expandTemplate() || !editor.isEditable()) {
            return;
        }
        var caret = editor.caret();
        var typed = document.text(abbreviationStart(caret), caret);
        var fitting = LiveTemplate.JAVA.stream().filter(each -> each.abbreviation().startsWith(typed)).toList();
        var from = fitting.isEmpty() ? caret : abbreviationStart(caret);
        var offered = fitting.isEmpty() ? LiveTemplate.JAVA : fitting;
        show(offered, true, template -> insert(template, from, caret, ""));
    }

    /**
     * Surround With: a popup of what to put the statements selected in, or the statement at the caret, or, when part of a
     * line is selected, the expression.
     */
    void surround() {
        if (highlighter.language() != Language.JAVA) {
            editor.showMessage("Surround With is for Java files");
            return;
        }
        if (!editor.isEditable()) {
            return;
        }
        var selection = editor.selections().getFirst();
        var start = selection.start();
        var end = selection.end();
        if (!selection.isEmpty() && (start.line() == end.line())) {
            var text = document.text(start, end);
            var whole = document.line(start.line()).strip();
            if (!text.strip().equals(whole) && !text.stripTrailing().endsWith(";")) {
                show(LiveTemplate.AROUND_EXPRESSION, false, template -> insert(template, start, end, text));
                return;
            }
        }
        var lines = selection.isEmpty() ? statement(start) : linesOf(selection);
        var first = document.line(lines.first());
        if (first.isBlank() && (lines.first() == lines.last())) {
            editor.showMessage("Select what to surround, or put the caret in a statement");
            return;
        }
        var indent = first.substring(0, first.length() - first.stripLeading().length());
        var deeper = indent + " ".repeat(CodeEditor.TAB_SIZE);
        var held = new ArrayList<String>();
        for (var line : document.lines().subList(lines.first(), lines.last() + 1)) {
            var stripped = line.startsWith(indent) ? line.substring(indent.length()) : line.stripLeading();
            if (held.isEmpty()) {
                held.add(stripped);
            } else {
                held.add(stripped.isBlank() ? "" : deeper + stripped);
            }
        }
        var from = new Pos(lines.first(), indent.length());
        show(LiveTemplate.AROUND_STATEMENTS, false, template -> insert(template, from, lineEnd(lines.last()), String.join("\n", held)));
    }

    /**
     * The lines of the innermost statement around a position; its own line when there is none.
     */
    private Lines statement(Pos pos) {
        var found = new Lines(pos.line(), pos.line());
        var best = new Pos(-1, 0);
        for (var container : ranges().containers()) {
            for (var part : container.parts()) {
                var holds = (part.kind() == JavaRanges.Kind.STATEMENT) &&
                    (part.start().line() <= pos.line()) &&
                    (pos.line() <= part.end().line());
                if (holds && best.isBefore(part.start())) {
                    best = part.start();
                    found = new Lines(part.start().line(), part.end().line());
                }
            }
        }
        return found;
    }

    @FunctionalInterface
    private interface Chosen {

        void insert(LiveTemplate template);
    }

    private void show(List<LiveTemplate> templates, boolean abbreviated, Chosen chosen) {
        var menu = new JPopupMenu();
        for (var template : templates) {
            var item = new JMenuItem(template.description());
            if (abbreviated) {
                item.setText("<html><b>" + template.abbreviation() + "</b>&nbsp;&nbsp;" + template.description() + "</html>");
            }
            item.setName(template.abbreviation());
            var version = document.version();
            item.addActionListener(_ -> {
                MenuSelectionManager.defaultManager().clearSelectedPath();
                if (document.version() == version) {
                    chosen.insert(template);
                }
            });
            menu.add(item);
        }
        popup = menu;
        var at = editor.pointBelow(editor.caret());
        menu.show(editor, at.x, at.y);
        MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[] {menu, (MenuElement) menu.getComponent(0)});
    }
}
