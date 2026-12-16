package decaf4j.markdown;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns Markdown into HTML, for a preview of a Markdown file. It knows the parts of CommonMark that READMEs and notes
 * use, and GitHub's tables and strikethrough: ATX and setext headings, paragraphs and hard line breaks, block quotes,
 * bullet and ordered lists (nested, tight or loose), fenced and indented code, thematic breaks, HTML blocks and inline
 * HTML, emphasis and strong emphasis, code spans, links and images (inline, and by reference to a definition),
 * autolinks and bare URLs, backslash escapes and entities. YAML front matter (between {@code ---} lines at the top) is
 * shown as GitHub shows it: as a table of its keys and values, or as code when it is not that simple. It is not a full CommonMark implementation: emphasis is
 * matched more simply than CommonMark's delimiter rules, and a construct it does not know shows as text. Headings get
 * ids as GitHub gives them, so links to {@code #a-heading} go there.
 */
public final class Markdown {

    private Markdown() {
    }

    /**
     * The blocks a Markdown text is made of, nested as quotes and lists nest them.
     */
    sealed interface Block {
    }

    value record Heading(int level, String text) implements Block {
    }

    value record Paragraph(String text) implements Block {
    }

    /**
     * Code, with the language its fence names (empty for none).
     */
    value record Code(String language, String text) implements Block {
    }

    value record Quote(List<Block> blocks) implements Block {
    }

    /**
     * A list; a tight one's items are not wrapped in paragraphs.
     */
    value record ListBlock(boolean ordered, int start, boolean tight, List<List<Block>> items) implements Block {
    }

    /**
     * A table; each alignment is "left", "right", "center" or empty.
     */
    value record Table(List<String> alignments, List<String> header, List<List<String>> rows) implements Block {
    }

    value record Rule() implements Block {
    }

    value record Html(String html) implements Block {
    }

    /**
     * Where a reference such as {@code [text][name]} goes, from its definition {@code [name]: url "title"}.
     */
    value record Target(String url, String title) {
    }

    private static final Pattern FENCE = Pattern.compile("( {0,3})(`{3,}|~{3,})(.*)");
    private static final Pattern ATX = Pattern.compile(" {0,3}(#{1,6})(?:[ \\t]+(.*?))??(?:[ \\t]+#+)?[ \\t]*");
    private static final Pattern RULE = Pattern.compile(" {0,3}(?:(?:\\*[ \\t]*){3,}|(?:-[ \\t]*){3,}|(?:_[ \\t]*){3,})");
    private static final Pattern SETEXT = Pattern.compile(" {0,3}(=+|-+)[ \\t]*");
    private static final Pattern QUOTE = Pattern.compile(" {0,3}> ?(.*)");
    private static final Pattern ITEM = Pattern.compile("( {0,3})([-+*]|\\d{1,9}[.)])(?:( +)(.*)|[ \\t]*)");
    private static final Pattern HTML_BLOCK =
        Pattern.compile(" {0,3}<(?:[a-zA-Z][a-zA-Z0-9-]*(?:[ \\t/>].*|)|/[a-zA-Z][a-zA-Z0-9-]*[ \\t]*>.*|!--.*|![A-Z].*|\\?.*)");
    private static final Pattern TABLE_DELIMITER =
        Pattern.compile("[ \\t]*\\|?[ \\t]*:?-+:?[ \\t]*(?:\\|[ \\t]*:?-+:?[ \\t]*)*\\|?[ \\t]*");
    private static final Pattern DEFINITION = Pattern.compile(
        " {0,3}\\[([^\\]]+)\\]:[ \\t]*<?([^\\s>]+)>?(?:[ \\t]+(?:\"([^\"]*)\"|'([^']*)'|\\(([^)]*)\\)))?[ \\t]*");

    /**
     * The HTML that {@code markdown} makes: the body of a page, without {@code <html>} or {@code <body>}.
     */
    public static String toHtml(String markdown) {
        var lines = new ArrayList<String>();
        for (var line : markdown.split("\r\n|\r|\n", -1)) {
            lines.add(expandTabs(line));
        }
        var frontMatter = frontMatter(lines);
        if (frontMatter != null) {
            lines.subList(0, frontMatter.lines()).clear();
        }
        var targets = new HashMap<String, Target>();
        var blocks = new ArrayList<Block>();
        if (frontMatter != null) {
            blocks.add(frontMatter.block());
        }
        blocks.addAll(parse(withoutDefinitions(lines, targets)));
        var renderer = new Renderer(Map.copyOf(targets));
        renderer.blocks(blocks, false);
        return renderer.out.toString();
    }

    /**
     * Front matter: the block it shows as, and how many lines it took, its {@code ---} lines included.
     */
    private value record FrontMatter(Block block, int lines) {
    }

    private static final Pattern YAML_ENTRY = Pattern.compile("([A-Za-z0-9_][A-Za-z0-9_ .-]*):(?:[ \\t]+(.*))?");

    /**
     * The YAML front matter the lines start with, or null when they start with none.
     */
    private static FrontMatter frontMatter(List<String> lines) {
        if (lines.isEmpty() || !lines.getFirst().strip().equals("---")) {
            return null;
        }
        var end = -1;
        for (var k = 1; k < lines.size(); k++) {
            var line = lines.get(k).strip();
            if (line.equals("---") || line.equals("...")) {
                end = k;
                break;
            }
        }
        if (end < 2) {
            return null;
        }
        var yaml = lines.subList(1, end);
        var keys = new ArrayList<String>();
        var values = new ArrayList<String>();
        for (var line : yaml) {
            var entry = YAML_ENTRY.matcher(line);
            if (!entry.matches()) {
                return new FrontMatter(new Code("yaml", String.join("\n", yaml) + "\n"), end + 1);
            }
            keys.add(entry.group(1).strip());
            values.add((entry.group(2) == null) ? "" : entry.group(2).strip());
        }
        var alignments = keys.stream().map(_ -> "").toList();
        return new FrontMatter(new Table(alignments, List.copyOf(keys), List.of(List.copyOf(values))), end + 1);
    }

    /**
     * The blocks of some lines, as they are at the top of a file or inside a quote or a list item.
     */
    static List<Block> parse(List<String> lines) {
        var blocks = new ArrayList<Block>();
        var i = 0;
        while (i < lines.size()) {
            var line = lines.get(i);
            if (line.isBlank()) {
                i++;
                continue;
            }
            Matcher m;
            if (indent(line) >= 4) {
                var code = new ArrayList<String>();
                while ((i < lines.size()) && (lines.get(i).isBlank() || (indent(lines.get(i)) >= 4))) {
                    var codeLine = lines.get(i++);
                    code.add(codeLine.isBlank() ? "" : codeLine.substring(4));
                }
                while (code.getLast().isEmpty()) {
                    code.removeLast();
                }
                blocks.add(new Code("", String.join("\n", code) + "\n"));
            } else if ((m = fence(line)) != null) {
                var opening = m.group(2);
                var info = m.group(3).strip();
                var text = new StringBuilder();
                i++;
                while (i < lines.size()) {
                    var codeLine = lines.get(i++);
                    if (closes(codeLine, opening)) {
                        break;
                    }
                    text.append(codeLine.substring(Math.min(indent(codeLine), m.group(1).length()))).append('\n');
                }
                blocks.add(new Code(info.isEmpty() ? "" : info.split("\\s+")[0], text.toString()));
            } else if ((m = ATX.matcher(line)).matches()) {
                blocks.add(new Heading(m.group(1).length(), (m.group(2) == null) ? "" : m.group(2).strip()));
                i++;
            } else if (RULE.matcher(line).matches()) {
                blocks.add(new Rule());
                i++;
            } else if (QUOTE.matcher(line).matches()) {
                var quoted = new ArrayList<String>();
                while (i < lines.size()) {
                    var quoteLine = lines.get(i);
                    var q = QUOTE.matcher(quoteLine);
                    if (q.matches()) {
                        quoted.add(q.group(1));
                    } else if (!quoteLine.isBlank() && !quoted.getLast().isBlank() && !startsBlock(quoteLine)) {
                        // A lazy line, going on with the quote's paragraph.
                        quoted.add(quoteLine);
                    } else {
                        break;
                    }
                    i++;
                }
                blocks.add(new Quote(parse(quoted)));
            } else if (ITEM.matcher(line).matches()) {
                i = list(lines, i, blocks);
            } else if (HTML_BLOCK.matcher(line).matches()) {
                var html = new ArrayList<String>();
                while ((i < lines.size()) && !lines.get(i).isBlank()) {
                    html.add(lines.get(i++));
                }
                blocks.add(new Html(String.join("\n", html)));
            } else if (isTableStart(lines, i)) {
                i = table(lines, i, blocks);
            } else {
                i = paragraph(lines, i, blocks);
            }
        }
        return blocks;
    }

    private static int paragraph(List<String> lines, int i, List<Block> blocks) {
        var text = new ArrayList<String>();
        text.add(lines.get(i++).stripLeading());
        while (i < lines.size()) {
            var line = lines.get(i);
            if (line.isBlank()) {
                break;
            }
            var setext = SETEXT.matcher(line);
            if (setext.matches()) {
                blocks.add(new Heading(setext.group(1).startsWith("=") ? 1 : 2, String.join("\n", text).strip()));
                return i + 1;
            }
            if (interrupts(line)) {
                break;
            }
            text.add(line.stripLeading());
            i++;
        }
        blocks.add(new Paragraph(String.join("\n", text).strip()));
        return i;
    }

    /**
     * Reads the list that starts at line {@code i}, and returns the line after it.
     */
    private static int list(List<String> lines, int i, List<Block> blocks) {
        var first = ITEM.matcher(lines.get(i));
        first.matches();
        var ordered = Character.isDigit(first.group(2).charAt(0));
        var kind = first.group(2).charAt(first.group(2).length() - 1);
        var start = ordered ? Integer.parseInt(first.group(2).substring(0, first.group(2).length() - 1)) : 1;
        var items = new ArrayList<List<Block>>();
        var tight = true;
        while (i < lines.size()) {
            var m = ITEM.matcher(lines.get(i));
            if (!m.matches() || RULE.matcher(lines.get(i)).matches() || !sameKind(m.group(2), ordered, kind)) {
                break;
            }
            var markerEnd = m.group(1).length() + m.group(2).length();
            int contentIndent;
            String content;
            if (m.group(3) == null) {
                contentIndent = markerEnd + 1;
                content = "";
            } else if (m.group(3).length() > 4) {
                // Code indented in the item: its content starts one space after the marker.
                contentIndent = markerEnd + 1;
                content = m.group(3).substring(1) + m.group(4);
            } else {
                contentIndent = markerEnd + m.group(3).length();
                content = m.group(4);
            }
            var itemLines = new ArrayList<String>();
            itemLines.add(content);
            i++;
            while (i < lines.size()) {
                var line = lines.get(i);
                if (line.isBlank()) {
                    itemLines.add("");
                } else if (indent(line) >= contentIndent) {
                    itemLines.add(line.substring(contentIndent));
                } else if (!itemLines.getLast().isBlank() && !startsBlock(line) && !ITEM.matcher(line).matches()) {
                    itemLines.add(line.stripLeading());
                } else {
                    break;
                }
                i++;
            }
            var blanksAfter = 0;
            while ((itemLines.size() > 1) && itemLines.getLast().isBlank()) {
                itemLines.removeLast();
                blanksAfter++;
            }
            var itemBlocks = parse(itemLines);
            if ((itemBlocks.size() > 1) && itemLines.stream().anyMatch(String::isBlank)) {
                tight = false;
            }
            items.add(itemBlocks);
            if (blanksAfter > 0) {
                var next = (i < lines.size()) ? ITEM.matcher(lines.get(i)) : null;
                if ((next != null) && next.matches() && sameKind(next.group(2), ordered, kind)) {
                    tight = false;
                } else {
                    break;
                }
            }
        }
        blocks.add(new ListBlock(ordered, start, tight, items));
        return i;
    }

    private static boolean sameKind(String marker, boolean ordered, char kind) {
        return (Character.isDigit(marker.charAt(0)) == ordered) && (marker.charAt(marker.length() - 1) == kind);
    }

    private static boolean isTableStart(List<String> lines, int i) {
        return lines.get(i).contains("|") && (i + 1 < lines.size()) && lines.get(i + 1).contains("|")
            && TABLE_DELIMITER.matcher(lines.get(i + 1)).matches()
            && (cells(lines.get(i)).size() == cells(lines.get(i + 1)).size());
    }

    private static int table(List<String> lines, int i, List<Block> blocks) {
        var header = cells(lines.get(i));
        var alignments = new ArrayList<String>();
        for (var cell : cells(lines.get(i + 1))) {
            var left = cell.startsWith(":");
            var right = cell.endsWith(":");
            alignments.add((left && right) ? "center" : right ? "right" : left ? "left" : "");
        }
        i += 2;
        var rows = new ArrayList<List<String>>();
        while ((i < lines.size()) && !lines.get(i).isBlank() && !interrupts(lines.get(i))) {
            var row = new ArrayList<>(cells(lines.get(i++)));
            while (row.size() < header.size()) {
                row.add("");
            }
            rows.add(List.copyOf(row.subList(0, header.size())));
        }
        blocks.add(new Table(alignments, header, rows));
        return i;
    }

    /**
     * The cells of a table row, split at the bars not escaped with a backslash, without the bars at either end.
     */
    private static List<String> cells(String row) {
        var text = row.strip();
        if (text.startsWith("|")) {
            text = text.substring(1);
        }
        if (text.endsWith("|") && !text.endsWith("\\|")) {
            text = text.substring(0, text.length() - 1);
        }
        var cells = new ArrayList<String>();
        var cell = new StringBuilder();
        for (var k = 0; k < text.length(); k++) {
            var c = text.charAt(k);
            if ((c == '\\') && (k + 1 < text.length()) && (text.charAt(k + 1) == '|')) {
                cell.append('|');
                k++;
            } else if (c == '|') {
                cells.add(cell.toString().strip());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString().strip());
        return cells;
    }

    /**
     * Whether a line starts a block that ends a paragraph before it.
     */
    private static boolean interrupts(String line) {
        if (startsBlock(line)) {
            return true;
        }
        var item = ITEM.matcher(line);
        // Only a list that starts at 1, or a bullet list, and has content, can interrupt a paragraph.
        return item.matches() && (item.group(4) != null) && !item.group(4).isBlank()
            && (!Character.isDigit(item.group(2).charAt(0)) || item.group(2).startsWith("1") && (item.group(2).length() == 2));
    }

    private static boolean startsBlock(String line) {
        return (fence(line) != null) || ATX.matcher(line).matches() || RULE.matcher(line).matches()
            || QUOTE.matcher(line).matches() || HTML_BLOCK.matcher(line).matches();
    }

    private static Matcher fence(String line) {
        var m = FENCE.matcher(line);
        return (m.matches() && !(m.group(2).startsWith("`") && m.group(3).contains("`"))) ? m : null;
    }

    private static boolean closes(String line, String opening) {
        var text = line.strip();
        return (indent(line) < 4) && (text.length() >= opening.length())
            && text.chars().allMatch(c -> c == opening.charAt(0));
    }

    /**
     * The lines without the link reference definitions among them, which go into {@code targets}.
     */
    private static List<String> withoutDefinitions(List<String> lines, Map<String, Target> targets) {
        var kept = new ArrayList<String>();
        String fenceOpen = null;
        var afterBreak = true;
        for (var line : lines) {
            if (fenceOpen != null) {
                kept.add(line);
                if (closes(line, fenceOpen)) {
                    fenceOpen = null;
                }
                continue;
            }
            var fence = fence(line);
            var definition = DEFINITION.matcher(line);
            if (fence != null) {
                fenceOpen = fence.group(2);
            } else if (afterBreak && definition.matches()) {
                var title = (definition.group(3) != null) ? definition.group(3)
                    : (definition.group(4) != null) ? definition.group(4) : definition.group(5);
                targets.putIfAbsent(label(definition.group(1)), new Target(definition.group(2), title));
                continue;
            }
            afterBreak = line.isBlank();
            kept.add(line);
        }
        return kept;
    }

    private static String label(String text) {
        return text.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static int indent(String line) {
        var n = 0;
        while ((n < line.length()) && (line.charAt(n) == ' ')) {
            n++;
        }
        return n;
    }

    private static String expandTabs(String line) {
        if (line.indexOf('\t') < 0) {
            return line;
        }
        var out = new StringBuilder();
        for (var k = 0; k < line.length(); k++) {
            var c = line.charAt(k);
            if (c == '\t') {
                do {
                    out.append(' ');
                } while ((out.length() % 4) != 0);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Writes blocks as HTML. It is an identity class as a builder is: it collects the output and the heading ids given
     * so far, to number repeated ones as GitHub does.
     */
    private static final class Renderer {

        private static final Pattern ENTITY = Pattern.compile("&(?:#\\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});");
        private static final Pattern TAG = Pattern.compile(
            "</?[a-zA-Z][a-zA-Z0-9-]*(?:\\s+[a-zA-Z_:][a-zA-Z0-9_.:-]*(?:\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s\"'=<>`]+))?)*\\s*/?>"
                + "|<!--(?s:.*?)-->");
        private static final Pattern AUTOLINK = Pattern.compile("<([a-zA-Z][a-zA-Z0-9+.-]{1,31}:[^\\s<>]*)>");
        private static final Pattern EMAIL = Pattern.compile("<([^\\s@<>\\\\]+@[^\\s@<>\\\\]+\\.[^\\s@<>\\\\]+)>");
        private static final Pattern BARE_URL = Pattern.compile("(?:https?://|www\\.)[^\\s<]*[^\\s<?!.,:;*_~'\")\\]]");

        private final Map<String, Target> targets;
        private final StringBuilder out = new StringBuilder();
        private final Map<String, Integer> ids = new HashMap<>();

        Renderer(Map<String, Target> targets) {
            this.targets = targets;
        }

        void blocks(List<Block> blocks, boolean tight) {
            for (var block : blocks) {
                switch (block) {
                    case Heading(var level, var text) ->
                        out.append("<h").append(level).append(" id=\"").append(id(text)).append("\">").append(inline(text))
                            .append("</h").append(level).append(">\n");
                    case Paragraph(var text) when tight -> out.append(inline(text)).append('\n');
                    case Paragraph(var text) -> out.append("<p>").append(inline(text)).append("</p>\n");
                    case Code(var language, var text) -> {
                        out.append("<pre><code");
                        if (!language.isEmpty()) {
                            out.append(" class=\"language-").append(attribute(language)).append('"');
                        }
                        out.append('>').append(escape(text)).append("</code></pre>\n");
                    }
                    case Quote(var quoted) -> {
                        out.append("<blockquote>\n");
                        blocks(quoted, false);
                        out.append("</blockquote>\n");
                    }
                    case ListBlock(var ordered, var start, var tightList, var items) -> {
                        out.append(ordered ? ((start == 1) ? "<ol>" : "<ol start=\"" + start + "\">") : "<ul>").append('\n');
                        for (var item : items) {
                            out.append("<li>");
                            blocks(item, tightList);
                            if (out.charAt(out.length() - 1) == '\n') {
                                out.setLength(out.length() - 1);
                            }
                            out.append("</li>\n");
                        }
                        out.append(ordered ? "</ol>" : "</ul>").append('\n');
                    }
                    case Table(var alignments, var header, var rows) -> {
                        out.append("<table>\n<thead>\n");
                        row("th", alignments, header);
                        out.append("</thead>\n");
                        if (!rows.isEmpty()) {
                            out.append("<tbody>\n");
                            for (var row : rows) {
                                row("td", alignments, row);
                            }
                            out.append("</tbody>\n");
                        }
                        out.append("</table>\n");
                    }
                    case Rule() -> out.append("<hr>\n");
                    case Html(var html) -> out.append(html).append('\n');
                }
            }
        }

        private void row(String cell, List<String> alignments, List<String> cells) {
            out.append("<tr>");
            for (var k = 0; k < cells.size(); k++) {
                out.append('<').append(cell);
                if (!alignments.get(k).isEmpty()) {
                    out.append(" align=\"").append(alignments.get(k)).append('"');
                }
                out.append('>').append(inline(cells.get(k))).append("</").append(cell).append('>');
            }
            out.append("</tr>\n");
        }

        /**
         * A heading's id, as GitHub makes it: lower case, without punctuation, spaces as hyphens, numbered when repeated.
         */
        private String id(String text) {
            var plain = text.replaceAll("[`*_~]|!?\\[([^\\]]*)\\]\\([^)]*\\)", "$1").toLowerCase(Locale.ROOT);
            var slug = new StringBuilder();
            plain.codePoints().forEach(c -> {
                if (Character.isLetterOrDigit(c) || (c == '-') || (c == '_')) {
                    slug.appendCodePoint(c);
                } else if (c == ' ') {
                    slug.append('-');
                }
            });
            var base = slug.toString();
            var count = ids.merge(base, 1, Integer::sum);
            return attribute((count == 1) ? base : base + "-" + (count - 1));
        }

        /**
         * The HTML of a paragraph's or a heading's text.
         */
        String inline(String text) {
            var html = new StringBuilder();
            var i = 0;
            while (i < text.length()) {
                var c = text.charAt(i);
                var next = (i + 1 < text.length()) ? text.charAt(i + 1) : '\0';
                switch (c) {
                    case '\\' -> {
                        if (next == '\n') {
                            html.append("<br>\n");
                            i += 2;
                        } else if ((next != '\0') && isPunctuation(next)) {
                            html.append(escape(String.valueOf(next)));
                            i += 2;
                        } else {
                            html.append('\\');
                            i++;
                        }
                    }
                    case '`' -> i = codeSpan(text, i, html);
                    case '!' -> {
                        var end = (next == '[') ? link(text, i + 1, true, html) : -1;
                        if (end < 0) {
                            html.append('!');
                            i++;
                        } else {
                            i = end;
                        }
                    }
                    case '[' -> {
                        var end = link(text, i, false, html);
                        if (end < 0) {
                            html.append('[');
                            i++;
                        } else {
                            i = end;
                        }
                    }
                    case '<' -> i = angle(text, i, html);
                    case '*', '_' -> i = emphasis(text, i, html);
                    case '~' -> i = strikethrough(text, i, html);
                    case '&' -> {
                        var entity = ENTITY.matcher(text).region(i, text.length());
                        if (entity.lookingAt()) {
                            html.append(entity.group());
                            i = entity.end();
                        } else {
                            html.append("&amp;");
                            i++;
                        }
                    }
                    case '\n' -> {
                        var hard = (html.length() >= 2) && html.substring(html.length() - 2).equals("  ");
                        while ((!html.isEmpty()) && (html.charAt(html.length() - 1) == ' ')) {
                            html.setLength(html.length() - 1);
                        }
                        html.append(hard ? "<br>\n" : "\n");
                        i++;
                    }
                    case '>' -> {
                        html.append("&gt;");
                        i++;
                    }
                    case '"' -> {
                        html.append("&quot;");
                        i++;
                    }
                    default -> {
                        var url = BARE_URL.matcher(text).region(i, text.length());
                        if (((c == 'h') || (c == 'w')) && ((i == 0) || !Character.isLetterOrDigit(text.charAt(i - 1)))
                            && url.lookingAt()) {
                            var href = url.group().startsWith("www.") ? "http://" + url.group() : url.group();
                            html.append("<a href=\"").append(attribute(href)).append("\">").append(escape(url.group()))
                                .append("</a>");
                            i = url.end();
                        } else {
                            html.append(c);
                            i++;
                        }
                    }
                }
            }
            return html.toString();
        }

        private static int codeSpan(String text, int i, StringBuilder html) {
            var run = run(text, i, '`');
            var close = closingTicks(text, i + run, run);
            if (close < 0) {
                html.append("`".repeat(run));
                return i + run;
            }
            var code = text.substring(i + run, close).replace('\n', ' ');
            if ((code.length() > 2) && code.startsWith(" ") && code.endsWith(" ") && !code.isBlank()) {
                code = code.substring(1, code.length() - 1);
            }
            html.append("<code>").append(escape(code)).append("</code>");
            return close + run;
        }

        /**
         * Where a run of exactly {@code run} backticks starts at or after {@code from}, or -1.
         */
        private static int closingTicks(String text, int from, int run) {
            var k = from;
            while (k < text.length()) {
                if (text.charAt(k) == '`') {
                    var length = run(text, k, '`');
                    if (length == run) {
                        return k;
                    }
                    k += length;
                } else {
                    k++;
                }
            }
            return -1;
        }

        /**
         * Writes the link or image whose text starts with the bracket at {@code i}, and returns where it ends; -1 when
         * there is none there.
         */
        private int link(String text, int i, boolean image, StringBuilder html) {
            var close = closingBracket(text, i);
            if (close < 0) {
                return -1;
            }
            var label = text.substring(i + 1, close);
            Target target = null;
            var end = -1;
            if ((close + 1 < text.length()) && (text.charAt(close + 1) == '(')) {
                var inline = inlineTarget(text, close + 2);
                if (inline != null) {
                    target = inline.target();
                    end = inline.end();
                }
            }
            if (target == null) {
                var name = label;
                end = close + 1;
                if ((close + 1 < text.length()) && (text.charAt(close + 1) == '[')) {
                    var nameClose = text.indexOf(']', close + 2);
                    if (nameClose > 0) {
                        var given = text.substring(close + 2, nameClose);
                        name = given.isBlank() ? label : given;
                        end = nameClose + 1;
                    }
                }
                target = targets.get(label(name));
                if (target == null) {
                    return -1;
                }
            }
            var title = (target.title() == null) ? "" : " title=\"" + attribute(target.title()) + "\"";
            var url = attribute(target.url().replace(" ", "%20"));
            if (image) {
                html.append("<img src=\"").append(url).append("\" alt=\"").append(attribute(plain(label))).append('"')
                    .append(title).append('>');
            } else {
                html.append("<a href=\"").append(url).append('"').append(title).append('>').append(inline(label))
                    .append("</a>");
            }
            return end;
        }

        private value record Inline(Target target, int end) {
        }

        /**
         * The destination and title of an inline link, from just after its opening parenthesis; null when there is
         * none.
         */
        private static Inline inlineTarget(String text, int from) {
            var k = skipSpaces(text, from);
            String url;
            if ((k < text.length()) && (text.charAt(k) == '<')) {
                var close = text.indexOf('>', k);
                if (close < 0) {
                    return null;
                }
                url = text.substring(k + 1, close);
                k = close + 1;
            } else {
                var start = k;
                var depth = 0;
                while (k < text.length()) {
                    var c = text.charAt(k);
                    if (Character.isWhitespace(c) || ((c == ')') && (depth == 0))) {
                        break;
                    }
                    depth += (c == '(') ? 1 : (c == ')') ? -1 : 0;
                    k += ((c == '\\') && (k + 1 < text.length())) ? 2 : 1;
                }
                url = text.substring(start, k).replaceAll("\\\\(\\p{Punct})", "$1");
            }
            k = skipSpaces(text, k);
            String title = null;
            if ((k < text.length()) && ("\"'(".indexOf(text.charAt(k)) >= 0)) {
                var closing = (text.charAt(k) == '(') ? ')' : text.charAt(k);
                var close = text.indexOf(closing, k + 1);
                if (close < 0) {
                    return null;
                }
                title = text.substring(k + 1, close);
                k = skipSpaces(text, close + 1);
            }
            if ((k >= text.length()) || (text.charAt(k) != ')')) {
                return null;
            }
            return new Inline(new Target(url, title), k + 1);
        }

        private static int skipSpaces(String text, int k) {
            while ((k < text.length()) && Character.isWhitespace(text.charAt(k))) {
                k++;
            }
            return k;
        }

        /**
         * The bracket that closes the one at {@code open}, past nested brackets, escapes and code spans; or -1.
         */
        private static int closingBracket(String text, int open) {
            var depth = 0;
            var k = open;
            while (k < text.length()) {
                var c = text.charAt(k);
                if (c == '\\') {
                    k += 2;
                    continue;
                }
                if (c == '`') {
                    var run = run(text, k, '`');
                    var close = closingTicks(text, k + run, run);
                    k = (close < 0) ? k + run : close + run;
                    continue;
                }
                if (c == '[') {
                    depth++;
                } else if ((c == ']') && (--depth == 0)) {
                    return k;
                }
                k++;
            }
            return -1;
        }

        /**
         * An autolink, inline HTML as it is, or a {@code <} as text.
         */
        private static int angle(String text, int i, StringBuilder html) {
            var auto = AUTOLINK.matcher(text).region(i, text.length());
            if (auto.lookingAt()) {
                html.append("<a href=\"").append(attribute(auto.group(1))).append("\">").append(escape(auto.group(1)))
                    .append("</a>");
                return auto.end();
            }
            var email = EMAIL.matcher(text).region(i, text.length());
            if (email.lookingAt()) {
                html.append("<a href=\"mailto:").append(attribute(email.group(1))).append("\">")
                    .append(escape(email.group(1))).append("</a>");
                return email.end();
            }
            var tag = TAG.matcher(text).region(i, text.length());
            if (tag.lookingAt()) {
                html.append(tag.group());
                return tag.end();
            }
            html.append("&lt;");
            return i + 1;
        }

        /**
         * Emphasis (one delimiter), strong emphasis (two) or both (three), opened by the run of {@code *} or {@code _}
         * at {@code i}: closed by the nearest run as long, else the nearest one longer.
         */
        private int emphasis(String text, int i, StringBuilder html) {
            var d = text.charAt(i);
            var run = run(text, i, d);
            var after = i + run;
            var opens = (after < text.length()) && !Character.isWhitespace(text.charAt(after))
                && ((d == '*') || (i == 0) || !Character.isLetterOrDigit(text.charAt(i - 1)));
            if (opens) {
                for (var size = Math.min(run, 3); size >= 1; size--) {
                    var close = closingDelimiter(text, i + size, d, size);
                    if (close > i + size) {
                        var inner = inline(text.substring(i + size, close));
                        html.append(switch (size) {
                            case 1 -> "<em>" + inner + "</em>";
                            case 2 -> "<strong>" + inner + "</strong>";
                            default -> "<em><strong>" + inner + "</strong></em>";
                        });
                        html.append(String.valueOf(d).repeat(run - size));
                        return close + size;
                    }
                }
            }
            html.append(String.valueOf(d).repeat(run));
            return after;
        }

        private static int closingDelimiter(String text, int from, char d, int size) {
            for (var exact : new boolean[] {true, false}) {
                var k = from;
                while (k < text.length()) {
                    var c = text.charAt(k);
                    if (c == '\\') {
                        k += 2;
                    } else if (c == '`') {
                        var run = run(text, k, '`');
                        var close = closingTicks(text, k + run, run);
                        k = (close < 0) ? k + run : close + run;
                    } else if (c == d) {
                        var run = run(text, k, d);
                        var closes = !Character.isWhitespace(text.charAt(k - 1))
                            && ((d == '*') || (k + run >= text.length()) || !Character.isLetterOrDigit(text.charAt(k + run)));
                        if (closes && (exact ? (run == size) : (run > size))) {
                            return k;
                        }
                        k += run;
                    } else {
                        k++;
                    }
                }
            }
            return -1;
        }

        private int strikethrough(String text, int i, StringBuilder html) {
            var run = run(text, i, '~');
            if ((run == 2) && (i + 2 < text.length()) && !Character.isWhitespace(text.charAt(i + 2))) {
                var close = closingDelimiter(text, i + 2, '~', 2);
                if (close > i + 2) {
                    html.append("<s>").append(inline(text.substring(i + 2, close))).append("</s>");
                    return close + 2;
                }
            }
            html.append("~".repeat(run));
            return i + run;
        }

        private static int run(String text, int i, char c) {
            var k = i;
            while ((k < text.length()) && (text.charAt(k) == c)) {
                k++;
            }
            return k - i;
        }

        /**
         * An image's text without its markup, for its alt text.
         */
        private static String plain(String label) {
            return label.replaceAll("!?\\[([^\\]]*)\\]\\([^)]*\\)", "$1").replaceAll("[`*_~\\\\]", "");
        }

        private static boolean isPunctuation(char c) {
            return (c < 128) && ("!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~".indexOf(c) >= 0);
        }
    }

    static String escape(String text) {
        var out = new StringBuilder(text.length());
        for (var k = 0; k < text.length(); k++) {
            var c = text.charAt(k);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static String attribute(String text) {
        return escape(text);
    }
}
