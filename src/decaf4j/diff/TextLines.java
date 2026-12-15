package decaf4j.diff;

import decaf4j.models.Document;
import java.nio.charset.Charset;
import java.util.List;

/**
 * A file's lines for merging, without the empty line that a final line break would leave, plus what is needed to
 * write a merge result back in the same form: whether the text ended with a line break, its line separator and its
 * encoding.
 */
public value record TextLines(List<String> lines, boolean finalLineBreak, String lineSeparator, Charset charset, boolean byteOrderMark) {

    public static TextLines of(Document.Text text) {
        var content = text.content();
        var separator = content.contains("\r\n") ? "\r\n" : "\n";
        if (content.isEmpty()) {
            return new TextLines(List.of(), true, separator, text.charset(), text.byteOrderMark());
        }
        var lines = Document.splitLines(content);
        var finalLineBreak = (lines.size() > 1) && lines.getLast().isEmpty();
        if (finalLineBreak) {
            lines.removeLast();
        }
        return new TextLines(List.copyOf(lines), finalLineBreak, separator, text.charset(), text.byteOrderMark());
    }
}
