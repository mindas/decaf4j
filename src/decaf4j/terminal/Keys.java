package decaf4j.terminal;

/**
 * What a terminal sends a program for a key, a mouse event, pasted text or the window gaining or losing focus, as xterm
 * sends it: the arrows and the keys above them in their normal or application forms with the modifiers as xterm
 * encodes them ({@code ESC [ 1 ; 5 A} for Ctrl+Up), function keys, control characters for Ctrl with a letter, {@code ESC}
 * before a character for Alt, mouse reports in the SGR form or the old one, and pasted text between the bracketed
 * paste markers when the program asked for them.
 */
public final class Keys {

    /**
     * The keys that are not characters.
     */
    public enum Key {
        UP,
        DOWN,
        RIGHT,
        LEFT,
        HOME,
        END,
        INSERT,
        DELETE,
        PAGE_UP,
        PAGE_DOWN,
        F1,
        F2,
        F3,
        F4,
        F5,
        F6,
        F7,
        F8,
        F9,
        F10,
        F11,
        F12,
        ENTER,
        TAB,
        BACKSPACE,
        ESCAPE
    }

    /**
     * What happened with the mouse.
     */
    public enum MouseAction {
        PRESS,
        RELEASE,
        DRAG,
        MOVE,
        WHEEL_UP,
        WHEEL_DOWN
    }

    public static final int SHIFT = 1;
    public static final int ALT = 2;
    public static final int CTRL = 4;
    public static final int META = 8;

    private static final String ESC = "\u001b";
    private static final String CSI = "\u001b[";

    private Keys() {
    }

    /**
     * What {@code key} with {@code modifiers} sends, given the terminal's modes; null for nothing.
     */
    public static String key(Key key, int modifiers, Terminal terminal) {
        var m = (modifiers == 0) ? 0 : (modifiers + 1);
        var application = terminal.applicationCursorKeys();
        return switch (key) {
            case UP -> cursor('A', m, application);
            case DOWN -> cursor('B', m, application);
            case RIGHT -> cursor('C', m, application);
            case LEFT -> cursor('D', m, application);
            case HOME -> cursor('H', m, application);
            case END -> cursor('F', m, application);
            case INSERT -> tilde(2, m);
            case DELETE -> tilde(3, m);
            case PAGE_UP -> tilde(5, m);
            case PAGE_DOWN -> tilde(6, m);
            case F1 -> function('P', m);
            case F2 -> function('Q', m);
            case F3 -> function('R', m);
            case F4 -> function('S', m);
            case F5 -> tilde(15, m);
            case F6 -> tilde(17, m);
            case F7 -> tilde(18, m);
            case F8 -> tilde(19, m);
            case F9 -> tilde(20, m);
            case F10 -> tilde(21, m);
            case F11 -> tilde(23, m);
            case F12 -> tilde(24, m);
            case ENTER -> withAlt(terminal.newLineMode() ? "\r\n" : "\r", modifiers);
            case TAB -> ((modifiers & SHIFT) != 0) ? (CSI + "Z") : withAlt("\t", modifiers);
            case BACKSPACE -> ((modifiers & CTRL) != 0) ? withAlt("\b", modifiers) : withAlt("\u007f", modifiers);
            case ESCAPE -> withAlt(ESC, modifiers);
        };
    }

    /**
     * What a character typed with Ctrl or Alt (or both) sends: the control character for Ctrl with a letter or one of
     * {@code @[\]^_} (and Ctrl+Space and Ctrl+/ as xterm has them), with {@code ESC} before it for Alt; null when Ctrl
     * with that character means nothing.
     */
    public static String character(int codePoint, int modifiers) {
        var text = Character.toString(codePoint);
        if ((modifiers & CTRL) != 0) {
            var control = control(codePoint);
            if (control < 0) {
                return null;
            }
            text = Character.toString(control);
        }
        return withAlt(text, modifiers);
    }

    private static int control(int codePoint) {
        if ((codePoint >= 'a') && (codePoint <= 'z')) {
            return codePoint - 'a' + 1;
        }
        if ((codePoint >= '@') && (codePoint <= '_')) {
            return codePoint - '@';
        }
        return switch (codePoint) {
            case ' ', '2' -> 0;
            case '/', '7' -> 0x1F;
            case '3' -> 0x1B;
            case '4' -> 0x1C;
            case '5' -> 0x1D;
            case '6' -> 0x1E;
            case '8', '?' -> 0x7F;
            default -> -1;
        };
    }

    /**
     * Text pasted: line breaks as the Enter key sends them, between the bracketed paste markers when the program asked
     * for them, with any escape character taken out so pasted text cannot end the paste early or send a sequence.
     */
    public static String paste(String text, Terminal terminal) {
        var lines = text.replace("\r\n", "\r").replace('\n', '\r');
        if (!terminal.bracketedPaste()) {
            return lines;
        }
        return CSI + "200~" + lines.replace(ESC, "") + CSI + "201~";
    }

    /**
     * What the window gaining or losing focus sends, when the program asked to be told (mode 1004); else null.
     */
    public static String focus(boolean gained, Terminal terminal) {
        if (!terminal.focusEvents()) {
            return null;
        }
        return gained ? (CSI + "I") : (CSI + "O");
    }

    /**
     * What a mouse event at {@code column}, {@code row} (from 0) sends, when the program asked to be told of it; else
     * null. {@code button} is 0 for the left button, 1 the middle and 2 the right.
     */
    public static String mouse(MouseAction action, int button, int column, int row, int modifiers, Terminal terminal) {
        var tracking = terminal.mouseTracking();
        var reported = switch (action) {
            case PRESS -> tracking != Terminal.MouseTracking.NONE;
            case RELEASE, WHEEL_UP, WHEEL_DOWN -> (tracking != Terminal.MouseTracking.NONE) && (tracking != Terminal.MouseTracking.PRESS);
            case DRAG -> (tracking == Terminal.MouseTracking.DRAGS) || (tracking == Terminal.MouseTracking.MOVES);
            case MOVE -> tracking == Terminal.MouseTracking.MOVES;
        };
        if (!reported) {
            return null;
        }
        var code = switch (action) {
            case PRESS, RELEASE -> button;
            case DRAG -> button + 32;
            case MOVE -> 3 + 32;
            case WHEEL_UP -> 64;
            case WHEEL_DOWN -> 65;
        };
        if (tracking != Terminal.MouseTracking.PRESS) {
            code += (((modifiers & SHIFT) != 0) ? 4 : 0) + (((modifiers & ALT) != 0) ? 8 : 0) + (((modifiers & CTRL) != 0) ? 16 : 0);
        }
        if (terminal.sgrMouse()) {
            return CSI + "<" + code + ";" + (column + 1) + ";" + (row + 1) + ((action == MouseAction.RELEASE) ? "m" : "M");
        }
        if (action == MouseAction.RELEASE) {
            code = (code & ~3) | 3;
        }
        // The old form sends each number as one character; past 127 that would go out as two bytes of UTF-8.
        var x = column + 1 + 32;
        var y = row + 1 + 32;
        if ((x > 127) || (y > 127)) {
            return null;
        }
        return CSI + "M" + (char) (code + 32) + (char) x + (char) y;
    }

    private static String cursor(char letter, int m, boolean application) {
        if (m != 0) {
            return CSI + "1;" + m + letter;
        }
        return (application ? (ESC + "O") : CSI) + letter;
    }

    private static String function(char letter, int m) {
        return (m != 0) ? (CSI + "1;" + m + letter) : (ESC + "O" + letter);
    }

    private static String tilde(int number, int m) {
        return CSI + number + ((m != 0) ? (";" + m) : "") + "~";
    }

    private static String withAlt(String text, int modifiers) {
        return ((modifiers & ALT) != 0) ? (ESC + text) : text;
    }
}
