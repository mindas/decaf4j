package decaf4j.format;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.LinkedHashMultimap;
import decaf4j.format.JavaStructure.Brace;
import decaf4j.format.JavaStructure.ListKind;
import decaf4j.format.JavaStructure.Member;
import decaf4j.format.JavaStructure.Paren;
import decaf4j.format.JavaStructure.Role;
import decaf4j.format.JavaStructure.WrapList;
import decaf4j.format.JavaTokens.Kind;
import decaf4j.format.JavaTokens.Token;
import decaf4j.models.JavaCodeStyle;
import decaf4j.models.JavaCodeStyle.Setting;
import decaf4j.models.JavaCodeStyle.Wrap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * Reformat Code for Java: lays a file out as a {@link JavaCodeStyle} says, as IntelliJ IDEA's formatter does. It only
 * ever changes the whitespace between tokens (and the indentation of the lines inside a block comment), never a token,
 * and checks that it did not before it gives anything back; text blocks and strings are left exactly as they are.
 *
 * <p>The layout goes token by token. Each line's indent comes from the brackets it is in: a block's statements are one
 * indent in from the line that opened it, a statement that goes on over several lines takes a continuation indent from
 * where it began, a line inside parentheses a continuation indent from the line that opened them (or the column of the
 * list's first element, where the style aligns it), and a closing bracket at the start of a line lines up with the line
 * that opened it. Line breaks the user made are kept (as far as the style keeps them), and those the style wants
 * (after a statement, inside a block, before a brace on the next line) are added. A list that runs past the right
 * margin is wrapped as the style says, the outermost first, and the layout is done again until nothing more changes.
 *
 * <p>javac's parser says what each token is ({@link JavaStructure}); when it cannot parse part of the file, the tokens
 * there are laid out by what they look like.
 */
public final class JavaFormatter {

    /**
     * A change to the source: the text from {@code start} up to {@code end} replaced by {@code text}.
     */
    public value record Change(int start, int end, String text) {
    }

    /**
     * What reformatting came to: the new text, the changes from the old one, and a note for the user (as when javac
     * found syntax errors, so that some of the file was laid out by its tokens alone), or null.
     */
    public value record Result(String text, List<Change> changes, String note) {
    }

    /**
     * Why a file cannot be reformatted, as when its brackets do not match.
     *
     * <p>Identity class: it is an exception.
     */
    public static final class FormatException extends Exception {

        public FormatException(String message) {
            super(message);
        }
    }

    private static final Set<String> ASSIGNMENTS = Set.of("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=", ">>>=");

    private JavaFormatter() {
    }

    public static Result format(String source, JavaCodeStyle style) throws FormatException {
        return format(source, style, 0, source.length());
    }

    /**
     * Reformats the lines of {@code source} from the one {@code from} is on to the one {@code to} is on (offsets into
     * {@code source}); the rest stays as it is.
     */
    public static Result format(String source, JavaCodeStyle style, int from, int to) throws FormatException {
        var tokens = JavaTokens.lex(source);
        if (tokens.isEmpty()) {
            return new Result(source, List.of(), null);
        }
        var structure = JavaStructure.of(source, tokens);
        if (!structure.balanced) {
            var problem = (structure.syntaxError != null) ? ": " + structure.syntaxError : "";
            throw new FormatException("The file's brackets do not match, so it cannot be reformatted" + problem);
        }
        var layout = new Layout(source, structure, style);
        var formatted = layout.run();
        var changes = changes(source, tokens, formatted);
        var rangeStart = (from <= 0) ? 0 : source.lastIndexOf('\n', from - 1) + 1;
        var lineEnd = source.indexOf('\n', Math.min(to, source.length()));
        var rangeEnd = (lineEnd < 0) ? source.length() : lineEnd;
        if ((rangeStart > 0) || (rangeEnd < source.length())) {
            // A stretch of whitespace belongs to the line of the token after it.
            var kept = new ArrayList<Change>();
            for (var change : changes) {
                if ((change.end() >= rangeStart) && (change.end() <= rangeEnd)) {
                    kept.add(change);
                }
            }
            changes = kept;
            formatted = apply(source, changes);
        }
        String note = null;
        if (structure.syntaxError != null) {
            note = "javac found a syntax error (" + structure.syntaxError + "), so some of the file was laid out by its tokens alone";
        }
        return new Result(formatted, List.copyOf(changes), note);
    }

    /**
     * The text {@code changes}, in order and not overlapping, make of {@code source}.
     */
    public static String apply(String source, List<Change> changes) {
        var text = new StringBuilder(source.length());
        var at = 0;
        for (var change : changes) {
            text.append(source, at, change.start()).append(change.text());
            at = change.end();
        }
        return text.append(source, at, source.length()).toString();
    }

    /**
     * The changes that make {@code formatted} of {@code source}, which has the same tokens: one for each stretch of
     * whitespace between tokens that differs, and one for each comment whose lines were indented again. Throws when the
     * tokens are not the same, which would be a mistake of the formatter's, so that nothing is changed.
     */
    private static List<Change> changes(String source, List<Token> tokens, String formatted) {
        var after = JavaTokens.lex(formatted);
        if (after.size() != tokens.size()) {
            throw new IllegalStateException("Reformatting would change the code: " + tokens.size() + " tokens became " + after.size());
        }
        var changes = new ArrayList<Change>();
        var sourceAt = 0;
        var formattedAt = 0;
        for (var i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            var made = after.get(i);
            if ((token.kind() != made.kind()) || !sameText(token, made)) {
                throw new IllegalStateException(
                    "Reformatting would change the code at " + token.start() + ": " + token.text() + " became " + made.text()
                );
            }
            var gap = formatted.substring(formattedAt, made.start());
            if (!gap.equals(source.substring(sourceAt, token.start()))) {
                changes.add(new Change(sourceAt, token.start(), gap));
            }
            if (!token.text().equals(made.text())) {
                changes.add(new Change(token.start(), token.end(), made.text()));
            }
            sourceAt = token.end();
            formattedAt = made.end();
        }
        var tail = formatted.substring(formattedAt);
        if (!tail.equals(source.substring(sourceAt))) {
            changes.add(new Change(sourceAt, source.length(), tail));
        }
        return changes;
    }

    /**
     * Whether a token is the same in the formatted text: its very text, but for a comment, whose lines may have been
     * indented again.
     */
    private static boolean sameText(Token token, Token made) {
        if (!token.isComment() || !token.text().contains("\n")) {
            return token.text().equals(made.text());
        }
        return stripIndents(token.text()).equals(stripIndents(made.text()));
    }

    private static String stripIndents(String text) {
        var lines = text.split("\n", -1);
        var stripped = new StringBuilder();
        for (var line : lines) {
            stripped.append(line.strip()).append('\n');
        }
        return stripped.toString();
    }

    /**
     * Where a bracket's contents are, as the layout goes through them: a block of statements, or parentheses, brackets
     * or an array initializer's braces.
     *
     * <p>Identity class: the layout changes it as it goes through the brackets.
     */
    private static final class Frame {
        final boolean block;
        final int opener;
        final Brace brace;
        final int lineIndent;
        int contentIndent;
        boolean statementStart;
        int statementIndent;
        boolean switchBody;
        boolean caseSeen;
        int bodyDepthAtOpen;
        boolean oneLine;
        int list = -1;
        boolean aligned;
        boolean alignPending;
        int alignColumn = -1;
        int angles;
        boolean afterAnnotation;

        /**
         * Whether the element of the brackets being laid out started a line; its other lines are then indented further.
         */
        boolean elementStartedLine;

        Frame(boolean block, int opener, Brace brace, int lineIndent) {
            this.block = block;
            this.opener = opener;
            this.brace = brace;
            this.lineIndent = lineIndent;
        }

        boolean holdsDeclarations() {
            return block && ((opener < 0) || brace.isClassBody());
        }
    }

    /**
     * One run of the layout over a file, done again after each round of wrapping decisions.
     *
     * <p>Identity class: it holds the run's state as it goes.
     */
    private static final class Layout {
        private final String source;
        private final JavaStructure structure;
        private final List<Token> tokens;
        private final JavaCodeStyle style;
        private final int indentSize;
        private final int continuation;
        private final int tabSize;
        private final boolean useTabs;
        private final int margin;
        private final int[] listOfOpen;
        private final int[] listOfClose;
        private final int[] elementList;
        private final int[] elementOrdinal;
        private final int[] listOfDot;
        private final int[] memberLead;
        private final Member[] previousMember;
        private final boolean[] chopped;
        private final boolean[] wrapBefore;

        private StringBuilder out;
        private int column;
        private int line;
        private int lineIndent;
        private int oneLineDepth;
        private final int[] tokenLine;
        private final int[] tokenColumn;
        private final int[] tokenEndColumn;
        private List<Integer> lineLengths;
        private Deque<Frame> frames;

        Layout(String source, JavaStructure structure, JavaCodeStyle style) {
            this.source = source;
            this.structure = structure;
            this.tokens = structure.tokens;
            this.style = style;
            indentSize = style.number(Setting.INDENT);
            continuation = style.number(Setting.CONTINUATION_INDENT);
            tabSize = style.number(Setting.TAB_SIZE);
            useTabs = style.flag(Setting.USE_TAB_CHARACTER);
            margin = style.number(Setting.RIGHT_MARGIN);
            var n = tokens.size();
            listOfOpen = filled(n);
            listOfClose = filled(n);
            elementList = filled(n);
            elementOrdinal = filled(n);
            listOfDot = filled(n);
            for (var l = 0; l < structure.lists.size(); l++) {
                var list = structure.lists.get(l);
                listOfOpen[list.open()] = l;
                listOfClose[list.close()] = l;
                if (list.dot() >= 0) {
                    listOfDot[list.dot()] = l;
                }
                for (var e = 0; e < list.firstTokens().length; e++) {
                    elementList[list.firstTokens()[e]] = l;
                    elementOrdinal[list.firstTokens()[e]] = e;
                }
            }
            chopped = new boolean[structure.lists.size()];
            wrapBefore = new boolean[n];
            tokenLine = new int[n];
            tokenColumn = new int[n];
            tokenEndColumn = new int[n];
            memberLead = filled(n);
            previousMember = new Member[n];
            findMembers();
        }

        private static int[] filled(int n) {
            var array = new int[n];
            Arrays.fill(array, -1);
            return array;
        }

        /**
         * Finds where each member's blank lines go (before the comments on lines of their own just above it) and the
         * member before it in the same class, or in the file.
         */
        private void findMembers() {
            var last = new ArrayDeque<Member[]>();
            last.push(new Member[]{Member.NONE});
            for (var i = 0; i < tokens.size(); i++) {
                var token = tokens.get(i);
                if (token.is("{") && structure.braces[i].isClassBody()) {
                    last.push(new Member[]{Member.NONE});
                } else if (token.is("}") && structure.braces[i].isClassBody() && (last.size() > 1)) {
                    last.pop();
                }
                var member = structure.members[i];
                if (member == Member.NONE) {
                    continue;
                }
                previousMember[i] = last.peek()[0];
                last.peek()[0] = member;
                var lead = i;
                while ((lead > 0) && tokens.get(lead - 1).isComment() && startsLine(lead - 1)) {
                    lead--;
                }
                memberLead[lead] = i;
            }
        }

        /**
         * Whether a token is the first on its line in the source.
         */
        private boolean startsLine(int i) {
            var start = tokens.get(i).start();
            for (var at = start - 1; at >= 0; at--) {
                var c = source.charAt(at);
                if (c == '\n') {
                    return true;
                }
                if (!JavaTokens.isWhitespace(c)) {
                    return false;
                }
            }
            return true;
        }

        String run() {
            emit();
            for (var round = 0; round < 200; round++) {
                if (!decideWraps()) {
                    break;
                }
                emit();
            }
            return out.toString();
        }

        // ---- wrapping ----

        private Wrap wrapOf(ListKind kind) {
            return style.wrap((kind == ListKind.PARAMETERS) ? Setting.PARAMETERS_WRAP : Setting.CALL_ARGUMENTS_WRAP);
        }

        private boolean alignOf(ListKind kind) {
            return style.flag((kind == ListKind.PARAMETERS) ? Setting.PARAMETERS_ALIGN : Setting.CALL_ARGUMENTS_ALIGN);
        }

        private boolean newLineAfterParen(ListKind kind) {
            return style.flag(
                (kind == ListKind.PARAMETERS) ? Setting.PARAMETERS_NEW_LINE_AFTER_PAREN : Setting.CALL_ARGUMENTS_NEW_LINE_AFTER_PAREN
            );
        }

        private boolean rightParenOnNewLine(ListKind kind) {
            return style.flag(
                (kind == ListKind.PARAMETERS) ? Setting.PARAMETERS_RPAREN_ON_NEW_LINE : Setting.CALL_ARGUMENTS_RPAREN_ON_NEW_LINE
            );
        }

        /**
         * Wraps lists on the lines past the right margin, a list on each such line, and says whether anything changed.
         */
        private boolean decideWraps() {
            var openedOn = ArrayListMultimap.<Integer, Integer>create();
            var goesOnOn = LinkedHashMultimap.<Integer, Integer>create();
            for (var index = 0; index < structure.lists.size(); index++) {
                var list = structure.lists.get(index);
                if (wrapOf(list.kind()) == Wrap.NEVER) {
                    continue;
                }
                var openLine = tokenLine[list.open()];
                openedOn.put(openLine, index);
                for (var first : list.firstTokens()) {
                    if (tokenLine[first] > openLine) {
                        goesOnOn.put(tokenLine[first], index);
                    }
                }
            }
            var changed = false;
            for (var l = 0; l < lineLengths.size(); l++) {
                if (lineLengths.get(l) <= margin) {
                    continue;
                }
                var best = -1;
                for (var index : openedOn.get(l)) {
                    if (!chopped[index] &&
                        overflowsIn(structure.lists.get(index), l) &&
                        ((best < 0) || (tokenColumn[structure.lists.get(index).open()] < tokenColumn[structure.lists.get(best).open()]))) {
                        best = index;
                    }
                }
                if ((best >= 0) && wrapList(best, l)) {
                    changed = true;
                    continue;
                }
                for (var index : goesOnOn.get(l)) {
                    if (wrapList(index, l)) {
                        changed = true;
                        break;
                    }
                }
            }
            return changed;
        }

        /**
         * Whether wrapping a list opened on line {@code l} can shorten it: its parenthesis fits within the margin and
         * the list goes past it.
         */
        private boolean overflowsIn(WrapList list, int l) {
            var first = list.firstTokens()[0];
            if ((list.firstTokens().length == 1) && (first == list.lastTokens()[0]) && isString(tokens.get(first))) {
                // A line may be long because of a string literal, which a wrap would only move.
                return false;
            }
            if (tokenLine[list.close()] > l) {
                return tokenEndColumn[list.open()] <= margin;
            }
            // Punctuation after the list, as in f(a, b);, goes past the margin with it.
            var end = tokenEndColumn[list.close()];
            for (var j = list.close() + 1; (j < tokens.size()) && (tokenLine[j] == l) && isTrailing(tokens.get(j)); j++) {
                end = tokenEndColumn[j];
            }
            return (tokenEndColumn[list.open()] <= margin) && (end > margin);
        }

        private static boolean isTrailing(Token token) {
            return token.is(",") || token.is(";") || token.is(")") || token.is("]") || token.is("{");
        }

        /**
         * Wraps a list whose line {@code l} is too long: chops it down, or breaks the line before its first element that
         * runs past the margin. Says whether that changed anything.
         */
        private boolean wrapList(int index, int l) {
            var list = structure.lists.get(index);
            if (wrapOf(list.kind()) == Wrap.CHOP_IF_LONG) {
                if (chopped[index]) {
                    return false;
                }
                chopped[index] = true;
                return true;
            }
            for (var e = 0; e < list.firstTokens().length; e++) {
                var first = list.firstTokens()[e];
                var last = list.lastTokens()[e];
                if ((tokenLine[first] != l) || wrapBefore[first] || startsOutputLine(first)) {
                    continue;
                }
                var end = (tokenLine[last] == l) ? tokenEndColumn[last] : lineLengths.get(l);
                if ((end > margin) && ((e > 0) || newLineAfterParen(list.kind()))) {
                    wrapBefore[first] = true;
                    return true;
                }
            }
            return false;
        }

        private static boolean isString(Token token) {
            return (token.kind() == Kind.STRING) || (token.kind() == Kind.TEXT_BLOCK);
        }

        private boolean startsOutputLine(int i) {
            return (i == 0) || (tokenLine[i - 1] != tokenLine[i]);
        }

        // ---- emitting ----

        private void emit() {
            out = new StringBuilder(source.length() + source.length() / 8 + 16);
            column = 0;
            line = 0;
            lineIndent = 0;
            oneLineDepth = 0;
            lineLengths = new ArrayList<>();
            frames = new ArrayDeque<>();
            var root = new Frame(true, -1, Brace.CLASS, 0);
            root.contentIndent = 0;
            root.statementStart = true;
            frames.push(root);
            for (var i = 0; i < tokens.size(); i++) {
                var startedLine = false;
                if (i > 0) {
                    var newlines = newlines(i);
                    if (newlines > 0) {
                        newLine(newlines);
                        var indent = keepsFirstColumn(i) ? 0 : indent(i);
                        appendIndent(indent);
                        lineIndent = indent;
                        startedLine = true;
                    } else {
                        var spaces = spaces(i);
                        out.append(" ".repeat(spaces));
                        column += spaces;
                    }
                } else {
                    // The first token starts the file, blank lines and indents before it dropped.
                    lineIndent = 0;
                    startedLine = true;
                }
                beforeToken(i, startedLine);
                tokenLine[i] = line;
                tokenColumn[i] = column;
                appendToken(i);
                tokenEndColumn[i] = column;
                afterToken(i);
            }
            var last = tokens.getLast();
            if (source.substring(last.end()).indexOf('\n') >= 0) {
                lineLengths.add(column);
                out.append('\n');
                column = 0;
                line++;
            }
            lineLengths.add(column);
        }

        private void newLine(int count) {
            lineLengths.add(column);
            for (var k = 1; k < count; k++) {
                lineLengths.add(0);
            }
            out.append("\n".repeat(count));
            line += count;
            column = 0;
        }

        private void appendIndent(int indent) {
            out.append(indentText(indent));
            column = indent;
        }

        private String indentText(int width) {
            if (!useTabs) {
                return " ".repeat(Math.max(0, width));
            }
            return "\t".repeat(Math.max(0, width) / tabSize) + " ".repeat(Math.max(0, width) % tabSize);
        }

        /**
         * Whether a comment stays at the first column, where it was, as the style keeps comments there (commented-out
         * code, mostly).
         */
        private boolean keepsFirstColumn(int i) {
            var token = tokens.get(i);
            return style.flag(Setting.KEEP_FIRST_COLUMN_COMMENTS) &&
                ((token.kind() == Kind.LINE_COMMENT) || (token.kind() == Kind.BLOCK_COMMENT)) &&
                ((token.start() == 0) || (source.charAt(token.start() - 1) == '\n'));
        }

        private void appendToken(int i) {
            var token = tokens.get(i);
            var text = token.text();
            if (text.indexOf('\n') < 0) {
                out.append(text);
                column += width(text, column);
                return;
            }
            var parts = text.split("\n", -1);
            var reindent = (token.kind() == Kind.BLOCK_COMMENT) || (token.kind() == Kind.DOC_COMMENT);
            var shift = column - sourceColumn(token.start());
            out.append(parts[0]);
            for (var p = 1; p < parts.length; p++) {
                lineLengths.add(column + width(parts[p - 1], column));
                column = 0;
                line++;
                out.append('\n');
                var part = parts[p];
                if (reindent) {
                    var content = part.stripLeading();
                    if (content.isEmpty()) {
                        part = "";
                    } else if (content.startsWith("*")) {
                        part = indentText(tokenColumn[i] + 1) + content;
                    } else {
                        var lead = width(part.substring(0, part.length() - content.length()), 0);
                        part = indentText(Math.max(0, lead + shift)) + content;
                    }
                }
                out.append(part);
                column = width(part, 0);
            }
        }

        private int width(String text, int from) {
            var at = from;
            for (var k = 0; k < text.length(); k++) {
                at = (text.charAt(k) == '\t') ? (at / tabSize + 1) * tabSize : at + 1;
            }
            return at - from;
        }

        private int sourceColumn(int offset) {
            var lineStart = source.lastIndexOf('\n', offset - 1) + 1;
            return width(source.substring(lineStart, offset), 0);
        }

        // ---- line breaks ----

        private int newlinesIn(int from, int to) {
            var count = 0;
            for (var k = from; k < to; k++) {
                if (source.charAt(k) == '\n') {
                    count++;
                }
            }
            return count;
        }

        private int previousCode(int i) {
            for (var k = i - 1; k >= 0; k--) {
                if (!tokens.get(k).isComment()) {
                    return k;
                }
            }
            return -1;
        }

        private int nextCode(int i) {
            for (var k = i + 1; k < tokens.size(); k++) {
                if (!tokens.get(k).isComment()) {
                    return k;
                }
            }
            return -1;
        }

        private int newlines(int i) {
            var previous = tokens.get(i - 1);
            var token = tokens.get(i);
            var original = newlinesIn(previous.end(), token.start());
            var frame = frames.peek();
            var min = (previous.kind() == Kind.LINE_COMMENT) ? 1 : 0;
            if (token.isComment() && (original == 0)) {
                return min;
            }
            var code = previousCode(i);
            if (!token.isComment()) {
                if (forcedBreak(i, code, frame)) {
                    min = Math.max(min, 1);
                }
                if ((min == 0) && !previous.isComment() && joinsLine(i, code, frame)) {
                    return 0;
                }
            }
            var member = memberLead[i];
            if (member >= 0) {
                var blank = blankLinesBefore(member, code);
                if (blank >= 0) {
                    min = Math.max(min, blank + 1);
                }
            }
            if ((code >= 0) && !token.isComment()) {
                if (token.is("}") && structure.braces[i].isClassBody() && (code != structure.match[i])) {
                    min = Math.max(min, style.number(Setting.BLANK_LINES_BEFORE_CLASS_END) + 1);
                }
                if (tokens.get(code).is("{") && (structure.braces[code] == Brace.METHOD) && !token.is("}")) {
                    min = Math.max(min, style.number(Setting.BLANK_LINES_BEFORE_METHOD_BODY) + 1);
                }
            }
            if (oneLineDepth > 0) {
                min = (previous.kind() == Kind.LINE_COMMENT) ? 1 : 0;
            }
            var count = original;
            if (!style.flag(Setting.KEEP_LINE_BREAKS) && (original < 2)) {
                // Without kept line breaks, only blank lines stay.
                count = 0;
            }
            count = Math.min(count, maxNewlines(i, frame));
            return Math.max(count, min);
        }

        private int maxNewlines(int i, Frame frame) {
            var token = tokens.get(i);
            int keep;
            if (token.is("}") && !structure.braces[i].isInitializer()) {
                keep = style.number(Setting.KEEP_BLANK_LINES_BEFORE_RBRACE);
            } else if (frame.holdsDeclarations()) {
                keep = style.number(Setting.KEEP_BLANK_LINES_IN_DECLARATIONS);
            } else {
                keep = style.number(Setting.KEEP_BLANK_LINES_IN_CODE);
            }
            return keep + 1;
        }

        /**
         * The fewest blank lines before a member, by what it and the member before it are; -1 when the style says
         * nothing of the place.
         */
        private int blankLinesBefore(int member, int code) {
            var kind = structure.members[member];
            var before = previousMember[member];
            if (kind == Member.ENUM_CONSTANT) {
                return -1;
            }
            if ((code >= 0) && tokens.get(code).is("{") && structure.braces[code].isClassBody()) {
                return style.number(Setting.BLANK_LINES_AFTER_CLASS_HEADER);
            }
            if (before == null) {
                return -1;
            }
            return switch (kind) {
                case PACKAGE, NONE, ENUM_CONSTANT -> -1;
                case IMPORT -> switch (before) {
                    case PACKAGE -> Math.max(
                        style.number(Setting.BLANK_LINES_AFTER_PACKAGE),
                        style.number(Setting.BLANK_LINES_BEFORE_IMPORTS)
                    );
                    default -> -1;
                };
                default -> switch (before) {
                    case NONE -> -1;
                    case PACKAGE -> style.number(Setting.BLANK_LINES_AFTER_PACKAGE);
                    case IMPORT -> style.number(Setting.BLANK_LINES_AFTER_IMPORTS);
                    case ENUM_CONSTANT -> around(kind);
                    default -> Math.max(around(before), around(kind));
                };
            };
        }

        private int around(Member member) {
            return switch (member) {
                case FIELD -> style.number(Setting.BLANK_LINES_AROUND_FIELD);
                case METHOD, INITIALIZER -> style.number(Setting.BLANK_LINES_AROUND_METHOD);
                case CLASS -> style.number(Setting.BLANK_LINES_AROUND_CLASS);
                default -> 0;
            };
        }

        /**
         * Whether the style wants a line break before token {@code i}, whose code token before it is {@code code}.
         */
        private boolean forcedBreak(int i, int code, Frame frame) {
            if ((oneLineDepth > 0) || (code < 0)) {
                return false;
            }
            var token = tokens.get(i);
            var before = tokens.get(code);
            var role = structure.roles[i];
            if (before.is(";") && frame.block) {
                return true;
            }
            if (before.is("{") && !structure.braces[code].isInitializer()) {
                return true;
            }
            if (before.is("}") && !structure.braces[code].inExpression()) {
                var continues = (role == Role.DO_WHILE) ||
                    token.is("else") ||
                    token.is("catch") ||
                    token.is("finally") ||
                    token.is(")") ||
                    token.is(",") ||
                    token.is(";") ||
                    token.is(".") ||
                    token.is("]");
                if (!continues) {
                    return true;
                }
            }
            if ((structure.roles[code] == Role.CASE_COLON) && !token.is("{")) {
                return true;
            }
            if (annotationBreak(code)) {
                return true;
            }
            if (token.is("}") && !structure.braces[i].isInitializer()) {
                return true;
            }
            if (token.is("{") && (placement(i) == JavaCodeStyle.Brace.NEXT_LINE) && !(frame.block && frame.statementStart)) {
                return true;
            }
            if (before.is("}") && (keywordAfterBrace(i) != null) && style.flag(keywordAfterBrace(i))) {
                return true;
            }
            var list = elementList[i];
            if ((list >= 0) && chopped[list] && ((elementOrdinal[i] > 0) || newLineAfterParen(structure.lists.get(list).kind()))) {
                return true;
            }
            var closing = listOfClose[i];
            if ((closing >= 0) && chopped[closing] && rightParenOnNewLine(structure.lists.get(closing).kind())) {
                return true;
            }
            var dotted = listOfDot[i];
            if ((dotted >= 0) && chopped[dotted] && style.flag(Setting.CALL_ARGUMENTS_CHAINED_CALL_ON_NEW_LINE)) {
                return true;
            }
            return wrapBefore[i];
        }

        /**
         * Whether the style wants token {@code i} on the same line as the code before it: an {@code else}, {@code catch},
         * {@code finally} or a do loop's {@code while} after a brace, or a block's opening brace at the end of the line
         * before it.
         */
        private boolean joinsLine(int i, int code, Frame frame) {
            if ((code < 0) || (oneLineDepth > 0)) {
                return false;
            }
            var token = tokens.get(i);
            var keyword = keywordAfterBrace(i);
            if (tokens.get(code).is("}") && (keyword != null)) {
                return !style.flag(keyword);
            }
            return token.is("{") && (placement(i) == JavaCodeStyle.Brace.END_OF_LINE) && !(frame.block && frame.statementStart);
        }

        /**
         * The setting that puts a keyword that goes on after a closing brace on a line of its own; null when token
         * {@code i} is no such keyword.
         */
        private Setting keywordAfterBrace(int i) {
            var token = tokens.get(i);
            if (token.kind() != Kind.KEYWORD) {
                return null;
            }
            return switch (token.text()) {
                case "else" -> Setting.ELSE_ON_NEW_LINE;
                case "catch" -> Setting.CATCH_ON_NEW_LINE;
                case "finally" -> Setting.FINALLY_ON_NEW_LINE;
                case "while" -> (structure.roles[i] == Role.DO_WHILE) ? Setting.WHILE_ON_NEW_LINE : null;
                default -> null;
            };
        }

        /**
         * Where the style puts an opening brace; null for braces it says nothing of (array initializers, lambdas).
         */
        private JavaCodeStyle.Brace placement(int i) {
            return switch (structure.braces[i]) {
                case CLASS, ANONYMOUS_CLASS -> style.brace(Setting.CLASS_BRACE);
                case METHOD -> style.brace(Setting.METHOD_BRACE);
                case BLOCK, SWITCH, SWITCH_EXPRESSION -> style.brace(Setting.OTHER_BRACE);
                case LAMBDA, ARRAY_INITIALIZER, ANNOTATION_INITIALIZER -> null;
            };
        }

        private boolean annotationBreak(int i) {
            return switch (structure.annotationEnds[i]) {
                case CLASS -> style.flag(Setting.CLASS_ANNOTATIONS_ON_OWN_LINE);
                case METHOD -> style.flag(Setting.METHOD_ANNOTATIONS_ON_OWN_LINE);
                case FIELD -> style.flag(Setting.FIELD_ANNOTATIONS_ON_OWN_LINE);
                case NONE -> false;
            };
        }

        // ---- indents ----

        private int indent(int i) {
            var token = tokens.get(i);
            var frame = frames.peek();
            if (token.isComment()) {
                return commentIndent(i, frame);
            }
            if ((structure.match[i] >= 0) && (structure.match[i] == frame.opener) && isCloser(token)) {
                return frame.lineIndent;
            }
            if (!frame.block) {
                var base = (frame.aligned && (frame.alignColumn >= 0)) ? frame.alignColumn : frame.lineIndent + continuation;
                // A line that goes on with an element, rather than starting one, is indented further.
                return (startsElement(i, frame) || !frame.elementStartedLine) ? base : base + continuation;
            }
            if (frame.statementStart || structure.bodyStarts[i] || (frame.switchBody && (structure.roles[i] == Role.CASE_LABEL))) {
                return statementIndent(i, frame);
            }
            if ((keywordAfterBrace(i) != null) || token.is("else") || frame.afterAnnotation) {
                return frame.statementIndent;
            }
            if (token.is("{") && !structure.braces[i].isInitializer()) {
                // A brace on the next line lines up with its statement.
                return frame.statementIndent;
            }
            return frame.statementIndent + continuation;
        }

        /**
         * Whether token {@code i} starts an element of the brackets it is in: an argument, a parameter, a part of a for.
         */
        private boolean startsElement(int i, Frame frame) {
            var previous = previousCode(i);
            return (previous == frame.opener) || tokens.get(previous).is(",") || tokens.get(previous).is(";");
        }

        private static boolean isCloser(Token token) {
            return token.is(")") || token.is("]") || token.is("}");
        }

        private int statementIndent(int i, Frame frame) {
            var indent = frame.contentIndent;
            if (frame.switchBody) {
                var caseIndent = style.flag(Setting.INDENT_CASE_BRANCHES) ? frame.lineIndent + indentSize : frame.lineIndent;
                if (structure.roles[i] == Role.CASE_LABEL) {
                    indent = caseIndent;
                } else if (frame.caseSeen) {
                    indent = caseIndent + indentSize;
                } else {
                    indent = caseIndent;
                }
            }
            return indent + Math.max(0, structure.bodyDepth[i] - frame.bodyDepthAtOpen) * indentSize;
        }

        /**
         * A comment on a line of its own takes the indent of the code after it, but inside the block when that code
         * closes the block.
         */
        private int commentIndent(int i, Frame frame) {
            var next = nextCode(i);
            if (next < 0) {
                return frame.block ? frame.contentIndent : frame.lineIndent + continuation;
            }
            var token = tokens.get(next);
            if (isCloser(token) && (structure.match[next] == frame.opener)) {
                if (!frame.block) {
                    return frame.lineIndent + continuation;
                }
                if (frame.switchBody && frame.caseSeen) {
                    var caseIndent = style.flag(Setting.INDENT_CASE_BRANCHES) ? frame.lineIndent + indentSize : frame.lineIndent;
                    return caseIndent + indentSize;
                }
                return frame.contentIndent;
            }
            return indent(next);
        }

        // ---- state ----

        private void beforeToken(int i, boolean startedLine) {
            var token = tokens.get(i);
            var frame = frames.peek();
            if (token.isComment()) {
                return;
            }
            if (frame.alignPending) {
                frame.alignPending = false;
                frame.alignColumn = startedLine ? -1 : column;
            }
            if (!frame.block && startsElement(i, frame)) {
                frame.elementStartedLine = startedLine;
            }
            if (frame.block) {
                if (frame.statementStart || structure.bodyStarts[i]) {
                    frame.statementIndent = startedLine ? column : lineIndent;
                }
                if (frame.switchBody && (structure.roles[i] == Role.CASE_LABEL)) {
                    frame.caseSeen = true;
                }
                frame.afterAnnotation = false;
            }
        }

        private void afterToken(int i) {
            var token = tokens.get(i);
            if (token.isComment()) {
                return;
            }
            var frame = frames.peek();
            if (frame.block) {
                frame.statementStart = false;
            }
            var role = structure.roles[i];
            if (token.kind() == Kind.OPERATOR) {
                switch (token.text()) {
                    case "(", "[" -> {
                        var opened = new Frame(false, i, Brace.BLOCK, lineIndent);
                        opened.list = token.is("(") ? listOfOpen[i] : -1;
                        opened.aligned = (opened.list >= 0) && alignOf(structure.lists.get(opened.list).kind());
                        opened.alignPending = true;
                        frames.push(opened);
                    }
                    case "{" -> open(i);
                    case ")", "]", "}" -> close(i);
                    case ";" -> {
                        if (frame.block) {
                            frame.statementStart = true;
                        }
                    }
                    case "," -> {
                        if (frame.block && structure.memberCommas[i]) {
                            frame.statementStart = true;
                        }
                    }
                    case ":" -> {
                        if (frame.block && ((role == Role.CASE_COLON) || (role == Role.LABEL_COLON))) {
                            frame.statementStart = true;
                        }
                    }
                    case "<" -> {
                        if (role != Role.BINARY) {
                            frame.angles++;
                        }
                    }
                    case ">", ">>", ">>>" -> {
                        if (role != Role.BINARY) {
                            frame.angles = Math.max(0, frame.angles - token.text().length());
                        }
                    }
                    default -> {
                    }
                }
            }
            if (annotationBreak(i) && frames.peek().block) {
                frames.peek().afterAnnotation = true;
            }
        }

        private void open(int i) {
            var brace = structure.braces[i];
            if (brace.isInitializer()) {
                var opened = new Frame(false, i, brace, lineIndent);
                frames.push(opened);
                return;
            }
            // A statement's block is indented from where the statement starts, not from a wrapped line of its header.
            var parent = frames.peek();
            var base = (parent.block && !brace.inExpression()) ? parent.statementIndent : lineIndent;
            var opened = new Frame(true, i, brace, base);
            opened.contentIndent = base + indentSize;
            opened.statementStart = true;
            opened.statementIndent = opened.contentIndent;
            opened.switchBody = (brace == Brace.SWITCH) || (brace == Brace.SWITCH_EXPRESSION);
            opened.bodyDepthAtOpen = structure.bodyDepth[i];
            var close = structure.match[i];
            var onOneLine = (close > i) && (newlinesIn(tokens.get(i).start(), tokens.get(close).end()) == 0);
            opened.oneLine = (oneLineDepth > 0) || (keepsInOneLine(brace) && onOneLine);
            if (opened.oneLine) {
                oneLineDepth++;
            }
            frames.push(opened);
        }

        private boolean keepsInOneLine(Brace brace) {
            return switch (brace) {
                case METHOD -> style.flag(Setting.KEEP_SIMPLE_METHODS_IN_ONE_LINE);
                case LAMBDA -> style.flag(Setting.KEEP_SIMPLE_LAMBDAS_IN_ONE_LINE);
                case CLASS, ANONYMOUS_CLASS -> style.flag(Setting.KEEP_SIMPLE_CLASSES_IN_ONE_LINE);
                case BLOCK -> style.flag(Setting.KEEP_SIMPLE_BLOCKS_IN_ONE_LINE);
                default -> false;
            };
        }

        private void close(int i) {
            var opener = structure.match[i];
            if ((frames.size() <= 1) || (frames.peek().opener != opener)) {
                return;
            }
            var closed = frames.pop();
            if (closed.oneLine) {
                oneLineDepth--;
            }
            var parent = frames.peek();
            if (!closed.block || !parent.block || closed.brace.inExpression()) {
                return;
            }
            var next = nextCode(i);
            if (next < 0) {
                parent.statementStart = true;
                return;
            }
            var token = tokens.get(next);
            var continues = (structure.roles[next] == Role.DO_WHILE) ||
                token.is("else") ||
                token.is("catch") ||
                token.is("finally") ||
                token.is(";") ||
                token.is(",") ||
                token.is(")") ||
                token.is(".");
            parent.statementStart = !continues;
        }

        // ---- spaces ----

        private int spaces(int i) {
            var a = tokens.get(i - 1);
            var b = tokens.get(i);
            if (a.isComment() || b.isComment()) {
                // Spaces next to a comment on a line are the user's, as when trailing comments are lined up.
                var gap = source.substring(a.end(), b.start());
                if (gap.isEmpty()) {
                    return (b.kind() == Kind.LINE_COMMENT) ? 1 : 0;
                }
                return gap.contains("\t") ? 1 : gap.length();
            }
            if (nonSealed(i - 1) || nonSealed(i - 2)) {
                return 0;
            }
            var space = space(i, a, b);
            if (!space && wouldJoin(a, b)) {
                space = true;
            }
            return space ? 1 : 0;
        }

        /**
         * Whether {@code non-sealed} starts at token {@code i}, written as one word.
         */
        private boolean nonSealed(int i) {
            return (i >= 0) &&
                (i + 2 < tokens.size()) &&
                tokens.get(i).text().equals("non") &&
                tokens.get(i + 1).text().equals("-") &&
                tokens.get(i + 2).text().equals("sealed") &&
                (tokens.get(i).end() == tokens.get(i + 1).start()) &&
                (tokens.get(i + 1).end() == tokens.get(i + 2).start());
        }

        /**
         * Whether two tokens written with nothing between them would be read as other tokens.
         */
        private static boolean wouldJoin(Token a, Token b) {
            if (a.isWord() && b.isWord()) {
                return true;
            }
            var joined = JavaTokens.lex(a.text() + b.text());
            return (joined.size() != 2) || !joined.get(0).text().equals(a.text());
        }

        private boolean flag(Setting setting) {
            return style.flag(setting);
        }

        /**
         * Whether there is a space between tokens {@code a} and {@code b} ({@code b} is token {@code i}) on one line.
         */
        private boolean space(int i, Token a, Token b) {
            var frame = frames.peek();
            if (a.is("@")) {
                return false;
            }
            if (b.is(",")) {
                return flag(Setting.SPACE_BEFORE_COMMA);
            }
            if (a.is(",")) {
                return (frame.angles > 0) ? flag(Setting.SPACE_AFTER_TYPE_ARGUMENT_COMMA) : flag(Setting.SPACE_AFTER_COMMA);
            }
            if (b.is(";")) {
                // As in for (; ; ).
                return a.is(";") && !frame.block && flag(Setting.SPACE_AFTER_FOR_SEMICOLON);
            }
            if (a.is(";")) {
                if (frame.block) {
                    // The end of a block kept in one line, as in {return x;}, is spaced as its start is.
                    return !b.is("}") || flag(Setting.SPACE_WITHIN_BRACES);
                }
                return flag(Setting.SPACE_AFTER_FOR_SEMICOLON);
            }
            if (a.is("(")) {
                return !b.is(")") ? within(i - 1) : emptyWithin(i - 1);
            }
            if (b.is(")")) {
                return within(structure.match[i]);
            }
            if (a.is(".") || b.is(".")) {
                return false;
            }
            if (a.is("::") || b.is("::")) {
                return flag(Setting.SPACE_AROUND_METHOD_REFERENCE);
            }
            if (b.is("...")) {
                return false;
            }
            if (a.is("...")) {
                return true;
            }
            if (b.is("(")) {
                var decided = beforeParen(i, a);
                if (decided != null) {
                    return decided;
                }
            }
            if (a.is("[")) {
                return !b.is("]") && flag(Setting.SPACE_WITHIN_BRACKETS);
            }
            if (b.is("]")) {
                return flag(Setting.SPACE_WITHIN_BRACKETS);
            }
            if (b.is("[")) {
                return false;
            }
            if (b.is("{")) {
                var decided = beforeBrace(i, a);
                if (decided != null) {
                    return decided;
                }
            }
            if (a.is("{")) {
                if (structure.braces[i - 1].isInitializer()) {
                    if (b.is("}")) {
                        return flag(Setting.SPACE_WITHIN_EMPTY_ARRAY_INITIALIZER_BRACES);
                    }
                    return flag(Setting.SPACE_WITHIN_ARRAY_INITIALIZER_BRACES);
                }
                return !b.is("}") && flag(Setting.SPACE_WITHIN_BRACES);
            }
            if (b.is("}")) {
                if (structure.braces[i].isInitializer()) {
                    return flag(Setting.SPACE_WITHIN_ARRAY_INITIALIZER_BRACES);
                }
                return flag(Setting.SPACE_WITHIN_BRACES);
            }
            if (a.is("}")) {
                var keyword = keywordAfterBrace(i);
                if (keyword != null) {
                    return switch (keyword) {
                        case ELSE_ON_NEW_LINE -> flag(Setting.SPACE_BEFORE_ELSE);
                        case CATCH_ON_NEW_LINE -> flag(Setting.SPACE_BEFORE_CATCH);
                        case FINALLY_ON_NEW_LINE -> flag(Setting.SPACE_BEFORE_FINALLY);
                        default -> flag(Setting.SPACE_BEFORE_WHILE);
                    };
                }
                return true;
            }
            if (b.kind() == Kind.OPERATOR) {
                var decided = beforeOperator(i, a, b);
                if (decided != null) {
                    return decided;
                }
            }
            if (a.kind() == Kind.OPERATOR) {
                var decided = afterOperator(i - 1, a, b);
                if (decided != null) {
                    return decided;
                }
            }
            if (a.is(")")) {
                if (structure.parens[i - 1] == Paren.CAST) {
                    return flag(Setting.SPACE_AFTER_TYPE_CAST);
                }
                return b.isWord();
            }
            if (a.is("]")) {
                return b.isWord();
            }
            return a.isWord() && b.isWord();
        }

        private boolean within(int open) {
            if (open < 0) {
                return false;
            }
            return switch (structure.parens[open]) {
                case CALL -> flag(Setting.SPACE_WITHIN_METHOD_CALL_PARENS);
                case DECLARATION -> flag(Setting.SPACE_WITHIN_METHOD_DECLARATION_PARENS);
                case ANNOTATION -> flag(Setting.SPACE_WITHIN_ANNOTATION_PARENS);
                case CAST -> flag(Setting.SPACE_WITHIN_CAST_PARENS);
                case IF, FOR, WHILE, SWITCH, TRY, CATCH, SYNCHRONIZED -> flag(Setting.SPACE_WITHIN_CONTROL_PARENS);
                case GROUP, LAMBDA -> tokens.get(open).is("(") && flag(Setting.SPACE_WITHIN_PARENS);
            };
        }

        private boolean emptyWithin(int open) {
            return (structure.parens[open] == Paren.CALL) && flag(Setting.SPACE_WITHIN_EMPTY_METHOD_CALL_PARENS);
        }

        private Boolean beforeParen(int i, Token a) {
            return switch (structure.parens[i]) {
                case CALL -> flag(Setting.SPACE_BEFORE_METHOD_CALL_PARENS);
                case DECLARATION -> flag(Setting.SPACE_BEFORE_METHOD_DECLARATION_PARENS);
                case ANNOTATION -> flag(Setting.SPACE_BEFORE_ANNOTATION_PARENS);
                case IF -> flag(Setting.SPACE_BEFORE_IF_PARENS);
                case FOR -> flag(Setting.SPACE_BEFORE_FOR_PARENS);
                case WHILE -> flag(Setting.SPACE_BEFORE_WHILE_PARENS);
                case SWITCH -> flag(Setting.SPACE_BEFORE_SWITCH_PARENS);
                case TRY -> flag(Setting.SPACE_BEFORE_TRY_PARENS);
                case CATCH -> flag(Setting.SPACE_BEFORE_CATCH_PARENS);
                case SYNCHRONIZED -> flag(Setting.SPACE_BEFORE_SYNCHRONIZED_PARENS);
                case GROUP, CAST, LAMBDA -> {
                    if (a.kind() == Kind.KEYWORD) {
                        yield !a.is("this") && !a.is("super");
                    }
                    if (a.kind() == Kind.IDENTIFIER) {
                        // Contextual keywords, as in yield (a) ? b : c, or case X x when (y).
                        yield a.is("yield") || a.is("when");
                    }
                    if (a.is(")")) {
                        yield (structure.parens[i - 1] == Paren.CAST) ? flag(Setting.SPACE_AFTER_TYPE_CAST) : false;
                    }
                    if (a.is(">") && (structure.roles[i - 1] == Role.BINARY)) {
                        yield null;
                    }
                    if (a.is("]") || a.is(">")) {
                        yield false;
                    }
                    yield null;
                }
            };
        }

        private Boolean beforeBrace(int i, Token a) {
            if (a.is("=") || a.is(",") || a.is("->") || a.is("{") || a.is(":")) {
                return null;
            }
            return switch (structure.braces[i]) {
                case ARRAY_INITIALIZER, ANNOTATION_INITIALIZER -> {
                    var afterType = a.is("]") || a.isWord() || a.is(">");
                    yield afterType ? flag(Setting.SPACE_BEFORE_ARRAY_INITIALIZER_LBRACE) : null;
                }
                case CLASS, ANONYMOUS_CLASS -> flag(Setting.SPACE_BEFORE_CLASS_LBRACE);
                case METHOD -> flag(Setting.SPACE_BEFORE_METHOD_LBRACE);
                case LAMBDA -> true;
                case BLOCK, SWITCH, SWITCH_EXPRESSION -> flag(Setting.SPACE_BEFORE_BLOCK_LBRACE);
            };
        }

        /**
         * What an operator token is, from javac's tree where it says, else from the token before it.
         */
        private enum Operator {
            ASSIGNMENT,
            LOGICAL,
            EQUALITY,
            RELATIONAL,
            BITWISE,
            ADDITIVE,
            MULTIPLICATIVE,
            SHIFT,
            UNARY,
            POSTFIX,
            TERNARY_QUESTION,
            TERNARY_COLON,
            FOREACH_COLON,
            ASSERT_COLON,
            OTHER_COLON,
            LAMBDA_ARROW,
            CASE_ARROW,
            WILDCARD,
            TYPE_OPEN,
            TYPE_CLOSE,
            TYPE_BOUND,
            IMPORT_STAR,
            AT,
            OTHER
        }

        private Operator operator(int i) {
            var token = tokens.get(i);
            var role = structure.roles[i];
            var text = token.text();
            if (ASSIGNMENTS.contains(text)) {
                return Operator.ASSIGNMENT;
            }
            return switch (text) {
                case "&&", "||" -> Operator.LOGICAL;
                case "==", "!=" -> Operator.EQUALITY;
                case "<=", ">=" -> Operator.RELATIONAL;
                case "<<" -> Operator.SHIFT;
                case "/", "%" -> Operator.MULTIPLICATIVE;
                case "^" -> Operator.BITWISE;
                case "!", "~" -> Operator.UNARY;
                case "+", "-" -> isBinary(i) ? Operator.ADDITIVE : Operator.UNARY;
                case "*" -> isBinary(i) ? Operator.MULTIPLICATIVE : Operator.IMPORT_STAR;
                case "++", "--" -> {
                    if (role == Role.POSTFIX) {
                        yield Operator.POSTFIX;
                    }
                    if (role == Role.UNARY) {
                        yield Operator.UNARY;
                    }
                    yield followsOperand(i) ? Operator.POSTFIX : Operator.UNARY;
                }
                case "<" -> (role == Role.BINARY) ? Operator.RELATIONAL : Operator.TYPE_OPEN;
                case ">" -> (role == Role.BINARY) ? Operator.RELATIONAL : Operator.TYPE_CLOSE;
                case ">>", ">>>" -> (role == Role.BINARY) ? Operator.SHIFT : Operator.TYPE_CLOSE;
                case "&", "|" -> (role == Role.BINARY) ? Operator.BITWISE : Operator.TYPE_BOUND;
                case "?" -> (role == Role.TERNARY_QUESTION) ? Operator.TERNARY_QUESTION : Operator.WILDCARD;
                case ":" -> switch (role) {
                    case TERNARY_COLON -> Operator.TERNARY_COLON;
                    case FOREACH_COLON -> Operator.FOREACH_COLON;
                    case ASSERT_COLON -> Operator.ASSERT_COLON;
                    default -> Operator.OTHER_COLON;
                };
                case "->" -> (role == Role.CASE_ARROW) ? Operator.CASE_ARROW : Operator.LAMBDA_ARROW;
                case "@" -> Operator.AT;
                default -> Operator.OTHER;
            };
        }

        /**
         * Whether an operator that may be unary or binary is binary: as javac's tree says, or, where it says nothing,
         * when it follows an operand.
         */
        private boolean isBinary(int i) {
            return switch (structure.roles[i]) {
                case BINARY -> true;
                case UNARY -> false;
                default -> followsOperand(i);
            };
        }

        private boolean followsOperand(int i) {
            if (i == 0) {
                return false;
            }
            var before = tokens.get(i - 1);
            if (before.isComment()) {
                var code = previousCode(i);
                if (code < 0) {
                    return false;
                }
                before = tokens.get(code);
            }
            if (before.is(")")) {
                return structure.parens[i - 1] != Paren.CAST;
            }
            if (before.kind() == Kind.KEYWORD) {
                return Set.of("this", "super", "true", "false", "null", "class").contains(before.text());
            }
            var postfix = (before.is("++") || before.is("--")) && (structure.roles[i - 1] == Role.POSTFIX);
            return (before.kind() != Kind.OPERATOR) || before.is("]") || postfix;
        }

        private Boolean around(Operator operator) {
            return switch (operator) {
                case ASSIGNMENT -> flag(Setting.SPACE_AROUND_ASSIGNMENT);
                case LOGICAL -> flag(Setting.SPACE_AROUND_LOGICAL);
                case EQUALITY -> flag(Setting.SPACE_AROUND_EQUALITY);
                case RELATIONAL -> flag(Setting.SPACE_AROUND_RELATIONAL);
                case BITWISE -> flag(Setting.SPACE_AROUND_BITWISE);
                case ADDITIVE -> flag(Setting.SPACE_AROUND_ADDITIVE);
                case MULTIPLICATIVE -> flag(Setting.SPACE_AROUND_MULTIPLICATIVE);
                case SHIFT -> flag(Setting.SPACE_AROUND_SHIFT);
                case TERNARY_QUESTION -> flag(Setting.SPACE_AROUND_TERNARY_QUESTION);
                case TERNARY_COLON -> flag(Setting.SPACE_AROUND_TERNARY_COLON);
                case FOREACH_COLON -> flag(Setting.SPACE_AROUND_FOREACH_COLON);
                case LAMBDA_ARROW -> flag(Setting.SPACE_AROUND_LAMBDA_ARROW);
                case ASSERT_COLON, CASE_ARROW, TYPE_BOUND -> true;
                default -> null;
            };
        }

        private Boolean beforeOperator(int i, Token a, Token b) {
            var operator = operator(i);
            var around = around(operator);
            if (around != null) {
                return around;
            }
            return switch (operator) {
                case POSTFIX, OTHER_COLON, TYPE_CLOSE, IMPORT_STAR -> false;
                case UNARY -> {
                    if ((a.kind() == Kind.KEYWORD) || (a.kind() == Kind.IDENTIFIER)) {
                        yield true;
                    }
                    if (a.is(")")) {
                        yield (structure.parens[i - 1] == Paren.CAST) ? flag(Setting.SPACE_AFTER_TYPE_CAST) : true;
                    }
                    yield null;
                }
                case WILDCARD, TYPE_OPEN -> {
                    if (a.kind() == Kind.KEYWORD) {
                        yield true;
                    }
                    yield (a.kind() == Kind.OPERATOR) ? null : false;
                }
                case AT -> (a.isWord() || a.is(")") || a.is(">")) ? Boolean.TRUE : null;
                default -> null;
            };
        }

        private Boolean afterOperator(int i, Token a, Token b) {
            var operator = operator(i);
            var around = around(operator);
            if (around != null) {
                return around;
            }
            return switch (operator) {
                case UNARY -> flag(Setting.SPACE_AROUND_UNARY);
                case POSTFIX -> b.isWord();
                case OTHER_COLON -> true;
                case WILDCARD -> b.isWord();
                case TYPE_OPEN, IMPORT_STAR, AT -> false;
                case TYPE_CLOSE -> b.isWord() && (structure.roles[i] != Role.TYPE_ARGUMENTS_BEFORE_NAME);
                default -> null;
            };
        }
    }
}
