package decaf4j.terminal;

/**
 * How a terminal cell looks, packed into a {@code long} so a screen line keeps its cells' looks in one array: the
 * foreground colour in bits 0–25, the background colour in bits 26–51, and the flags ({@link #BOLD} and the rest) in
 * bits 52–63.
 *
 * <p>A colour is 26 bits: the kind in bits 24–25 and the value below them. The default colour (the colour scheme's text
 * or background) is 0; an indexed colour ({@code SGR 30–37, 90–97, 38;5;n}) holds its index in the 256-colour palette;
 * a direct colour ({@code SGR 38;2;r;g;b}) holds its RGB value.
 */
public final class Style {

    public static final long DEFAULT = 0;

    public static final int DEFAULT_COLOR = 0;

    public static final int BOLD = 1;
    public static final int FAINT = 1 << 1;
    public static final int ITALIC = 1 << 2;
    public static final int UNDERLINE = 1 << 3;
    public static final int BLINK = 1 << 4;
    public static final int INVERSE = 1 << 5;
    public static final int INVISIBLE = 1 << 6;
    public static final int STRIKE = 1 << 7;
    public static final int OVERLINE = 1 << 8;
    public static final int DOUBLE_UNDERLINE = 1 << 9;
    public static final int CURLY_UNDERLINE = 1 << 10;

    private static final int COLOR_BITS = 26;
    private static final long COLOR_MASK = (1L << COLOR_BITS) - 1;
    private static final int FLAG_SHIFT = 52;
    private static final int INDEXED = 1 << 24;
    private static final int RGB = 2 << 24;

    private Style() {
    }

    public static int foreground(long style) {
        return (int) (style & COLOR_MASK);
    }

    public static int background(long style) {
        return (int) ((style >>> COLOR_BITS) & COLOR_MASK);
    }

    public static int flags(long style) {
        return (int) (style >>> FLAG_SHIFT);
    }

    public static boolean has(long style, int flag) {
        return (flags(style) & flag) != 0;
    }

    static long withForeground(long style, int color) {
        return (style & ~COLOR_MASK) | (color & COLOR_MASK);
    }

    static long withBackground(long style, int color) {
        return (style & ~(COLOR_MASK << COLOR_BITS)) | ((color & COLOR_MASK) << COLOR_BITS);
    }

    static long withFlag(long style, int flag, boolean on) {
        var bits = ((long) flag) << FLAG_SHIFT;
        return on ? (style | bits) : (style & ~bits);
    }

    /**
     * The look of a cell erased in {@code style}: blank in its background colour, as xterm erases.
     */
    static long erased(long style) {
        return withBackground(DEFAULT, background(style));
    }

    /**
     * A colour of the 256-colour palette: 0–7 the standard colours, 8–15 their bright ones, 16–231 a 6×6×6 cube and
     * 232–255 greys.
     */
    public static int indexed(int index) {
        return INDEXED | (index & 0xFF);
    }

    public static int rgb(int rgb) {
        return RGB | (rgb & 0xFFFFFF);
    }

    public static boolean isIndexed(int color) {
        return (color & ~0xFFFFFF) == INDEXED;
    }

    public static boolean isRgb(int color) {
        return (color & ~0xFFFFFF) == RGB;
    }

    /**
     * An indexed colour's index, or a direct colour's RGB value.
     */
    public static int value(int color) {
        return color & 0xFFFFFF;
    }

    /**
     * The RGB value of a palette colour from 16 on, which every xterm-like terminal computes the same way; the first
     * 16 come from the colour scheme.
     */
    public static int paletteRgb(int index) {
        if (index >= 232) {
            var grey = 8 + ((index - 232) * 10);
            return (grey << 16) | (grey << 8) | grey;
        }
        var cube = index - 16;
        var red = cubeLevel(cube / 36);
        var green = cubeLevel((cube / 6) % 6);
        var blue = cubeLevel(cube % 6);
        return (red << 16) | (green << 8) | blue;
    }

    private static int cubeLevel(int step) {
        return (step == 0) ? 0 : (55 + (step * 40));
    }
}
