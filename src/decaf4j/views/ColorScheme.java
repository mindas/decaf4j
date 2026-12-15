package decaf4j.views;

import decaf4j.syntax.Lexer;
import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The colours the editor is drawn in, and the panes drawn like it: the console, and the panes of the diff and merge
 * windows; and the colours of file names by their git status, in the project tree, the git panel and the editor's
 * tabs. A dark scheme (one with a dark background) puts the rest of the window in FlatLaf's dark look, a light one
 * in its light look.
 *
 * <p>{@code builtIn} schemes come with decaf4j and cannot be changed; the user's own are kept by {@link ColorSchemes}.
 */
value record ColorScheme(String name, boolean builtIn, List<Color> colors) {

    /**
     * The parts of the settings dialog's list of colours.
     */
    enum Group {
        EDITOR("Editor"),
        SYNTAX("Syntax"),
        GUTTER("Gutter"),
        DEBUGGER("Debugger"),
        CONSOLE("Console"),
        TERMINAL("Terminal"),
        DIFF("Diff and merge"),
        FILE_STATUS("File status");

        private final String label;

        Group(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    /**
     * What a colour is for, with the name it has in a scheme's file and in the settings dialog.
     */
    enum Key {
        BACKGROUND(Group.EDITOR, "editor.background", "Background"),
        TEXT(Group.EDITOR, "editor.text", "Text"),
        CURRENT_LINE(Group.EDITOR, "editor.currentLine", "Caret line"),
        SELECTION(Group.EDITOR, "editor.selection", "Selection"),
        SEARCH_MATCH(Group.EDITOR, "editor.searchMatch", "Search match"),
        BRACKET_MATCH(Group.EDITOR, "editor.bracketMatch", "Matching brackets"),
        BRACKET_UNMATCHED(Group.EDITOR, "editor.bracketUnmatched", "Bracket without a match"),
        ERROR_UNDERLINE(Group.EDITOR, "editor.errorUnderline", "Error underline"),
        WARNING_UNDERLINE(Group.EDITOR, "editor.warningUnderline", "Warning underline"),
        CARET(Group.EDITOR, "editor.caret", "Caret"),
        FLASH(Group.EDITOR, "editor.flash", "Line gone to"),
        LINK(Group.EDITOR, "editor.link", "Link"),
        KEYWORD(Group.SYNTAX, "syntax.keyword", "Keyword"),
        TYPE(Group.SYNTAX, "syntax.type", "Type"),
        METHOD(Group.SYNTAX, "syntax.method", "Method"),
        STRING(Group.SYNTAX, "syntax.string", "String"),
        NUMBER(Group.SYNTAX, "syntax.number", "Number"),
        COMMENT(Group.SYNTAX, "syntax.comment", "Comment"),
        DOC_COMMENT(Group.SYNTAX, "syntax.docComment", "Doc comment"),
        ANNOTATION(Group.SYNTAX, "syntax.annotation", "Annotation"),
        LINE_NUMBER(Group.GUTTER, "gutter.lineNumber", "Line number"),
        CURRENT_LINE_NUMBER(Group.GUTTER, "gutter.currentLineNumber", "Caret line's number"),
        GUTTER_SEPARATOR(Group.GUTTER, "gutter.separator", "Separator"),
        BLAME_OLD(Group.GUTTER, "gutter.blameOld", "Blame, oldest change"),
        BLAME_NEW(Group.GUTTER, "gutter.blameNew", "Blame, newest change"),
        IMPLEMENTED(Group.GUTTER, "gutter.implemented", "Implemented or overridden"),
        IMPLEMENTING(Group.GUTTER, "gutter.implementing", "Implements or overrides"),
        BREAKPOINT(Group.DEBUGGER, "debugger.breakpoint", "Breakpoint"),
        BREAKPOINT_LINE(Group.DEBUGGER, "debugger.breakpointLine", "Breakpoint line"),
        EXECUTION_LINE(Group.DEBUGGER, "debugger.executionLine", "Line stopped at"),
        EXECUTION_ARROW(Group.DEBUGGER, "debugger.executionArrow", "Arrow of the line stopped at"),
        CONSOLE_ERROR(Group.CONSOLE, "console.error", "Error output"),
        CONSOLE_INPUT(Group.CONSOLE, "console.input", "Input typed"),
        CONSOLE_SYSTEM(Group.CONSOLE, "console.system", "decaf4j's own lines"),
        TERMINAL_BLACK(Group.TERMINAL, "terminal.black", "Black"),
        TERMINAL_RED(Group.TERMINAL, "terminal.red", "Red"),
        TERMINAL_GREEN(Group.TERMINAL, "terminal.green", "Green"),
        TERMINAL_YELLOW(Group.TERMINAL, "terminal.yellow", "Yellow"),
        TERMINAL_BLUE(Group.TERMINAL, "terminal.blue", "Blue"),
        TERMINAL_MAGENTA(Group.TERMINAL, "terminal.magenta", "Magenta"),
        TERMINAL_CYAN(Group.TERMINAL, "terminal.cyan", "Cyan"),
        TERMINAL_WHITE(Group.TERMINAL, "terminal.white", "White"),
        TERMINAL_BRIGHT_BLACK(Group.TERMINAL, "terminal.brightBlack", "Bright black"),
        TERMINAL_BRIGHT_RED(Group.TERMINAL, "terminal.brightRed", "Bright red"),
        TERMINAL_BRIGHT_GREEN(Group.TERMINAL, "terminal.brightGreen", "Bright green"),
        TERMINAL_BRIGHT_YELLOW(Group.TERMINAL, "terminal.brightYellow", "Bright yellow"),
        TERMINAL_BRIGHT_BLUE(Group.TERMINAL, "terminal.brightBlue", "Bright blue"),
        TERMINAL_BRIGHT_MAGENTA(Group.TERMINAL, "terminal.brightMagenta", "Bright magenta"),
        TERMINAL_BRIGHT_CYAN(Group.TERMINAL, "terminal.brightCyan", "Bright cyan"),
        TERMINAL_BRIGHT_WHITE(Group.TERMINAL, "terminal.brightWhite", "Bright white"),
        INSERTED(Group.DIFF, "diff.inserted", "Inserted lines"),
        INSERTED_STRONG(Group.DIFF, "diff.insertedStrong", "Inserted characters"),
        DELETED(Group.DIFF, "diff.deleted", "Deleted lines"),
        DELETED_STRONG(Group.DIFF, "diff.deletedStrong", "Deleted characters"),
        MODIFIED(Group.DIFF, "diff.modified", "Changed lines"),
        MODIFIED_STRONG(Group.DIFF, "diff.modifiedStrong", "Changed characters"),
        CONFLICT(Group.DIFF, "diff.conflict", "Conflicting lines"),
        CONFLICT_STRONG(Group.DIFF, "diff.conflictStrong", "Conflicting characters"),
        FILE_MODIFIED(Group.FILE_STATUS, "fileStatus.modified", "Modified"),
        FILE_ADDED(Group.FILE_STATUS, "fileStatus.added", "Added"),
        FILE_DELETED(Group.FILE_STATUS, "fileStatus.deleted", "Deleted"),
        FILE_UNTRACKED(Group.FILE_STATUS, "fileStatus.untracked", "Untracked"),
        FILE_CONFLICTED(Group.FILE_STATUS, "fileStatus.conflicted", "Conflicted"),
        FILE_IGNORED(Group.FILE_STATUS, "fileStatus.ignored", "Ignored");

        private final Group group;
        private final String id;
        private final String label;

        Key(Group group, String id, String label) {
            this.group = group;
            this.id = id;
            this.label = label;
        }

        Group group() {
            return group;
        }

        /**
         * The member's name in a scheme's file.
         */
        String id() {
            return id;
        }

        String label() {
            return label;
        }
    }

    /**
     * The key of each of the lexer's token styles. Plain text, identifiers and punctuation are all {@link Key#TEXT}, so
     * they get one colour object and the editor can draw them in one run.
     */
    private static final List<Key> STYLES = List.of(
        Key.TEXT,
        Key.KEYWORD,
        Key.TYPE,
        Key.METHOD,
        Key.STRING,
        Key.NUMBER,
        Key.COMMENT,
        Key.DOC_COMMENT,
        Key.ANNOTATION,
        Key.TEXT,
        Key.TEXT
    );

    ColorScheme {
        if (colors.size() != Key.values().length) {
            throw new IllegalArgumentException("A scheme has a colour for each of the " + Key.values().length + " keys");
        }
        colors = List.copyOf(colors);
        if ((Lexer.PUNCTUATION + 1) != STYLES.size()) {
            throw new IllegalStateException("Each of the lexer's styles needs a colour");
        }
    }

    /**
     * A scheme with the colour of each key in {@code colors}, which has them all.
     */
    static ColorScheme of(String name, boolean builtIn, Map<Key, Color> colors) {
        var list = new ArrayList<Color>();
        for (var key : Key.values()) {
            var color = colors.get(key);
            if (color == null) {
                throw new IllegalArgumentException("No colour for " + key.id() + " in " + name);
            }
            list.add(color);
        }
        return new ColorScheme(name, builtIn, list);
    }

    Color color(Key key) {
        return colors.get(key.ordinal());
    }

    /**
     * The colour of text in one of the lexer's token styles.
     */
    Color style(int lexerStyle) {
        return color(STYLES.get(lexerStyle));
    }

    /**
     * Whether the background is dark, so the window around the editor is too.
     */
    boolean isDark() {
        var background = color(Key.BACKGROUND);
        var luma = (0.299 * background.getRed()) + (0.587 * background.getGreen()) + (0.114 * background.getBlue());
        return luma < 128;
    }

    /**
     * The scheme with one colour changed.
     */
    ColorScheme with(Key key, Color color) {
        var list = new ArrayList<Color>(colors);
        list.set(key.ordinal(), color);
        return new ColorScheme(name, builtIn, list);
    }

    /**
     * A user's scheme with these colours, named {@code newName}.
     */
    ColorScheme copy(String newName) {
        return new ColorScheme(newName, false, colors);
    }

    /**
     * {@code a} mixed with {@code b}, {@code weightOfA} of it {@code a}.
     */
    static Color mix(Color a, Color b, double weightOfA) {
        return new Color(
            (int) Math.round((a.getRed() * weightOfA) + (b.getRed() * (1 - weightOfA))),
            (int) Math.round((a.getGreen() * weightOfA) + (b.getGreen() * (1 - weightOfA))),
            (int) Math.round((a.getBlue() * weightOfA) + (b.getBlue() * (1 - weightOfA)))
        );
    }

    /**
     * A colour as {@code #RRGGBB}.
     */
    static String hex(Color color) {
        return String.format("#%06X", color.getRGB() & 0xFFFFFF);
    }

    /**
     * The colour of {@code #RRGGBB} (the {@code #} may be left out), or null when the text is not one.
     */
    static Color parseHex(String text) {
        if (text == null) {
            return null;
        }
        var digits = text.strip();
        if (digits.startsWith("#")) {
            digits = digits.substring(1);
        }
        if (!digits.matches("[0-9A-Fa-f]{6}")) {
            return null;
        }
        return new Color(Integer.parseInt(digits, 16));
    }
}
