package decaf4j.views;

import decaf4j.models.IdeSettings.FontChoice;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.GraphicsEnvironment;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.font.FontRenderContext;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.text.StyleContext;

/**
 * The fonts decaf4j can be drawn in: those installed, and Roboto and Roboto Mono, its defaults, which come with it in
 * FlatLaf's font jars (under the Apache License 2.0) so that it looks the same wherever it runs.
 *
 * <p>A font is looked up by its family as the settings name it. Java can map a family's plain style to one of its bold
 * or italic faces (as it does Liberation Sans when two versions of it are installed side by side, and Mukti), and then
 * gives that face for any name of the regular one too. Such a family cannot be drawn plain, so it is treated as one
 * that is not installed: it is not offered, and settings that name it fall back to the default family.
 */
final class Fonts {

    private static final String BUNDLED_FOLDER = "/com/formdev/flatlaf/fonts/";

    private static final List<String> BUNDLED = List.of(
        "roboto/Roboto-Regular.ttf",
        "roboto/Roboto-Bold.ttf",
        "roboto/Roboto-Italic.ttf",
        "roboto/Roboto-BoldItalic.ttf",
        "roboto_mono/RobotoMono-Regular.ttf",
        "roboto_mono/RobotoMono-Bold.ttf",
        "roboto_mono/RobotoMono-Italic.ttf",
        "roboto_mono/RobotoMono-BoldItalic.ttf"
    );

    /**
     * Whether the fonts that come with decaf4j have been registered with Java, which is done once, before any font is
     * looked up; the value means nothing.
     */
    private static final LazyConstant<Boolean> REGISTERED = LazyConstant.of(Fonts::registerBundled);

    /**
     * The families installed that can be drawn plain, the bundled ones included, sorted as their names are; looked up
     * once.
     */
    private static final LazyConstant<List<String>> FAMILIES = LazyConstant.of(Fonts::findFamilies);

    /**
     * The families of {@link #FAMILIES} whose letters are all as wide; looked up once.
     */
    private static final LazyConstant<List<String>> MONOSPACED = LazyConstant.of(Fonts::findMonospaced);

    private Fonts() {
    }

    /**
     * Makes the fonts that come with decaf4j known to macOS, so that a letter they lack is drawn in a system font that
     * has it; see {@link MacFonts}. Does nothing on other systems, where Java does that itself. Must be called before
     * AWT starts.
     */
    static void registerWithSystem() {
        MacFonts.register(BUNDLED_FOLDER, BUNDLED);
    }

    /**
     * The font the settings name, plain; in the family of {@code fallback} when the family named cannot be used.
     *
     * <p>It is a composite font, as FlatLaf's own are: a letter the family has no glyph for, such as a symbol drawn on
     * a button or a letter of another script, is drawn in a system font that has one, rather than as a box.
     */
    static Font font(FontChoice choice, FontChoice fallback) {
        REGISTERED.get();
        var font = regular(choice.family(), choice.size());
        if (font == null) {
            font = regular(fallback.family(), choice.size());
        }
        var family = (font == null) ? Font.DIALOG : font.getName();
        // Derived, so the font is not a UIResource that a look would take as its own and replace.
        return StyleContext.getDefaultStyleContext().getFont(family, Font.PLAIN, choice.size()).deriveFont((float) choice.size());
    }

    /**
     * The fonts tried, in turn, for keys an interface font cannot draw: macOS's own interface font, then Dialog, the
     * system font Java has everywhere.
     */
    private static final List<String> KEY_FAMILIES = List.of(".AppleSystemUIFont", Font.DIALOG);

    /**
     * Keys as this system writes them in menus: every modifier, and the keys whose names may be symbols. macOS writes
     * them as symbols, such as ⌘ ⇧ ⌥ ⌃ and arrows, which Roboto has none of.
     */
    private static final LazyConstant<String> KEY_TEXT = LazyConstant.of(Fonts::keyText);

    /**
     * The font to write keys in, as menus show their shortcuts: {@code font} when it can draw them all, else, at its
     * size, a system font that can. A font decaf4j registered itself, as Roboto, falls back to no other font for a
     * glyph it lacks on macOS, whose Dialog is no composite font that Java could lend glyphs from.
     */
    static Font forKeys(Font font) {
        var text = KEY_TEXT.get();
        if (font.canDisplayUpTo(text) < 0) {
            return font;
        }
        for (var family : KEY_FAMILIES) {
            var candidate = new Font(family, Font.PLAIN, font.getSize()).deriveFont(font.getSize2D());
            if (candidate.canDisplayUpTo(text) < 0) {
                return candidate;
            }
        }
        return font;
    }

    private static String keyText() {
        var all = InputEvent.SHIFT_DOWN_MASK | InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK
            | InputEvent.META_DOWN_MASK | InputEvent.ALT_GRAPH_DOWN_MASK;
        var text = new StringBuilder(InputEvent.getModifiersExText(all));
        for (var key : new int[] {
            KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER, KeyEvent.VK_ESCAPE,
            KeyEvent.VK_BACK_SPACE, KeyEvent.VK_DELETE, KeyEvent.VK_TAB, KeyEvent.VK_SPACE, KeyEvent.VK_PAGE_UP,
            KeyEvent.VK_PAGE_DOWN, KeyEvent.VK_HOME, KeyEvent.VK_END, KeyEvent.VK_BACK_QUOTE
        }) {
            text.append(KeyEvent.getKeyText(key));
        }
        return text.toString();
    }

    /**
     * Why a family cannot be used, as words that follow its name, such as "is not installed"; null when it can.
     */
    static String whyUnusable(String family) {
        REGISTERED.get();
        if (regular(family, 12) != null) {
            return null;
        }
        return isInstalledAtAll(family) ? "has no regular face that Java can find" : "is not installed";
    }

    static List<String> families() {
        return FAMILIES.get();
    }

    /**
     * The families fit for the editor, which needs all letters to be as wide.
     */
    static List<String> monospacedFamilies() {
        return MONOSPACED.get();
    }

    /**
     * The regular face of a family at a size, or null when the family is not installed or Java gives a bold or italic
     * face for it.
     */
    private static Font regular(String family, int size) {
        if (!isInstalledAtAll(family)) {
            return null;
        }
        var font = new Font(family, Font.PLAIN, size);
        return isStyled(font) ? null : font;
    }

    private static boolean isInstalledAtAll(String family) {
        // Java gives Dialog for a family it does not have.
        return !family.isBlank() && new Font(family, Font.PLAIN, 12).getFamily(Locale.ROOT).equalsIgnoreCase(family);
    }

    /**
     * Whether a face is a bold, italic or oblique one, as its name says after the name of its family.
     */
    private static boolean isStyled(Font face) {
        var name = face.getFontName(Locale.ROOT).toLowerCase(Locale.ROOT);
        var family = face.getFamily(Locale.ROOT).toLowerCase(Locale.ROOT);
        var style = name.startsWith(family) ? name.substring(family.length()) : name;
        return style.contains("bold") || style.contains("italic") || style.contains("oblique");
    }

    private static Boolean registerBundled() {
        var environment = GraphicsEnvironment.getLocalGraphicsEnvironment();
        for (var file : BUNDLED) {
            try (var in = Fonts.class.getResourceAsStream(BUNDLED_FOLDER + file)) {
                if (in != null) {
                    // False when a font of the same name is installed already, which is then used: nothing is lost.
                    environment.registerFont(Font.createFont(Font.TRUETYPE_FONT, in));
                }
            } catch (IOException | FontFormatException _) {
                // A face that cannot be read is left out; its family falls back to the default one, or to Dialog.
            }
        }
        return Boolean.TRUE;
    }

    private static List<String> findFamilies() {
        REGISTERED.get();
        var found = new ArrayList<String>();
        for (var family : GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT)) {
            // The settings strip a family's name, so one whose name ends in a space (as some do) cannot be chosen.
            if (family.equals(family.strip()) && (regular(family, 12) != null)) {
                found.add(family);
            }
        }
        return List.copyOf(found);
    }

    private static List<String> findMonospaced() {
        var context = new FontRenderContext(null, true, true);
        var found = new ArrayList<String>();
        for (var family : families()) {
            var font = new Font(family, Font.PLAIN, 12);
            if (font.canDisplayUpTo("iW0") != -1) {
                continue;
            }
            var narrow = font.getStringBounds("i", context).getWidth();
            var wide = font.getStringBounds("W", context).getWidth();
            if (Math.abs(narrow - wide) < 0.01) {
                found.add(family);
            }
        }
        return List.copyOf(found);
    }
}
