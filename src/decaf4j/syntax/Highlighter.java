package decaf4j.syntax;

import decaf4j.models.Document;
import decaf4j.models.Pos;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the tokens of every line of a document. When lines change it re-lexes them, and carries on into the following
 * lines only while their starting state differs from before, as when a block comment is opened or closed.
 */
public final class Highlighter implements Document.Listener {

    /**
     * An identifier in the document: its text, line, and start and end columns.
     */
    public value record Word(String text, int line, int start, int end) {
    }

    private static final class LineInfo {
        int startState;
        int endState;
        int[] tokens;
        boolean valid;
    }

    private final Document document;
    private final Language language;
    private final List<LineInfo> lines = new ArrayList<>();

    public Highlighter(Document document, Language language) {
        this.document = document;
        this.language = language;
        for (var i = 0; i < document.lineCount(); i++) {
            lines.add(new LineInfo());
        }
        relex(0, lines.size());
        document.addListener(this);
    }

    public Language language() {
        return language;
    }

    /**
     * Stops following the document's changes, when the editor showing it goes away while the document stays.
     */
    public void detach() {
        document.removeListener(this);
    }

    /**
     * The line's tokens, as (start, end, style) triples.
     */
    public int[] tokens(int line) {
        return lines.get(line).tokens;
    }

    /**
     * Returns the identifier whose characters include this position, or null.
     */
    public Word nameAt(Pos pos) {
        if ((pos.line() < 0) || (pos.line() >= document.lineCount())) {
            return null;
        }
        var tokens = tokens(pos.line());
        for (var i = 0; i < tokens.length; i += 3) {
            var inside = (pos.column() >= tokens[i]) && (pos.column() < tokens[i + 1]);
            if (inside && Lexer.isName(tokens[i + 2])) {
                var text = document.line(pos.line()).substring(tokens[i], tokens[i + 1]);
                return new Word(text, pos.line(), tokens[i], tokens[i + 1]);
            }
        }
        return null;
    }

    @Override
    public void linesChanged(int firstLine, int removedLines, int insertedLines) {
        lines.subList(firstLine, firstLine + removedLines).clear();
        var fresh = new ArrayList<LineInfo>(insertedLines);
        for (var i = 0; i < insertedLines; i++) {
            fresh.add(new LineInfo());
        }
        lines.addAll(firstLine, fresh);
        relex(firstLine, firstLine + insertedLines);
    }

    private void relex(int from, int changedEnd) {
        var state = (from == 0) ? Lexer.NORMAL : lines.get(from - 1).endState;
        for (var i = from; i < lines.size(); i++) {
            var info = lines.get(i);
            if ((i >= changedEnd) && info.valid && (info.startState == state)) {
                return;
            }
            var result = Lexer.lexLine(document.line(i), state, language);
            info.startState = state;
            info.endState = result.endState();
            info.tokens = result.tokens();
            info.valid = true;
            state = result.endState();
        }
    }
}
