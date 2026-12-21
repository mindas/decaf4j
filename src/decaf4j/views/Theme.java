package decaf4j.views;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import decaf4j.models.IdeSettings;
import decaf4j.models.IdeSettings.FontChoice;
import decaf4j.views.ColorScheme.Key;
import java.awt.Color;
import java.awt.Font;
import java.awt.Window;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.UIManager;
import javax.swing.plaf.FontUIResource;

/**
 * The colours and fonts decaf4j is drawn in.
 *
 * <p>The editor, and the panes drawn like it, take their colours from the {@linkplain #scheme() colour scheme in use};
 * the rest of the window from FlatLaf's dark or light look, whichever suits the scheme. Painting code reads the scheme
 * each time it paints. A component that keeps a colour, such as a viewport's background, sets it in a function given
 * to {@link #follow}, which runs again whenever another scheme or other fonts are put in use. All of it happens on the
 * event thread.
 *
 * <p>The rest of the window is drawn in the interface font, which FlatLaf gives each component as its default font
 * (so a component that only derives a style from it, through a FlatLaf style class, follows it with no more ado). The
 * editor, and the panes drawn like it, are drawn in the {@linkplain #editorFont() editor font}, which a component
 * sets in a function given to {@link #follow}.
 */
final class Theme {

    private static ColorScheme scheme = ColorSchemes.DARK;

    private static FontChoice interfaceFont = IdeSettings.DEFAULT_INTERFACE_FONT;

    private static FontChoice editorChoice = IdeSettings.DEFAULT_EDITOR_FONT;

    /**
     * The font of {@link #editorChoice}, or null until it is first needed.
     */
    private static Font editorFont;

    private Theme() {
    }

    /**
     * Puts the colour scheme and the fonts the settings name in use, with the scheme's look for the rest of the window,
     * before the first window opens; adds what went wrong reading the schemes, and fonts that cannot be used, to
     * {@code problems}, one line each.
     */
    static void setUp(IdeSettings settings, List<String> problems) {
        var schemes = ColorSchemes.standard();
        var chosen = schemes.named(settings.colorScheme());
        problems.addAll(schemes.problems());
        if (chosen == null) {
            problems.add("There is no colour scheme named " + settings.colorScheme() + "; " + ColorSchemes.DARK.name() + " is used");
            chosen = ColorSchemes.DARK;
        }
        scheme = chosen;
        checkInstalled(settings.interfaceFont(), IdeSettings.DEFAULT_INTERFACE_FONT, problems);
        checkInstalled(settings.editorFont(), IdeSettings.DEFAULT_EDITOR_FONT, problems);
        setFonts(settings.interfaceFont(), settings.editorFont());
        setUpLook(chosen.isDark());
        Followers.changed(Followers.Topic.THEME);
    }

    static ColorScheme scheme() {
        return scheme;
    }

    /**
     * A colour of the scheme in use.
     */
    static Color color(Key key) {
        return scheme.color(key);
    }

    /**
     * Puts another scheme in use, everywhere at once: the look of every window changes when the scheme is dark and the
     * look is light or the other way round, components that follow the scheme take its colours, and all is repainted.
     */
    static void use(ColorScheme next) {
        scheme = next;
        if (next.isDark() != FlatLaf.isLafDark()) {
            setUpLook(next.isDark());
            FlatLaf.updateUI();
        }
        Followers.changed(Followers.Topic.THEME);
        for (var window : Window.getWindows()) {
            window.repaint();
        }
    }

    /**
     * Puts other fonts in use, everywhere at once, as {@link #use} does another scheme: every window takes the interface
     * font, components that follow the theme take the editor font, and all is laid out again.
     */
    static void useFonts(FontChoice nextInterfaceFont, FontChoice nextEditorFont) {
        var interfaceChanged = !nextInterfaceFont.equals(interfaceFont);
        setFonts(nextInterfaceFont, nextEditorFont);
        if (interfaceChanged) {
            FlatLaf.updateUI();
        }
        Followers.changed(Followers.Topic.THEME);
        for (var window : Window.getWindows()) {
            window.revalidate();
            window.repaint();
        }
    }

    static FontChoice interfaceFont() {
        return interfaceFont;
    }

    static FontChoice editorFontChoice() {
        return editorChoice;
    }

    /**
     * Has a component take the scheme's colours and the editor font now, and again whenever another scheme or other
     * fonts are put in use.
     */
    static void follow(JComponent component, Runnable apply) {
        Followers.follow(component, Followers.Topic.THEME, apply);
    }

    /**
     * Has a component take the editor font now, and again whenever other fonts are put in use.
     */
    static void followEditorFont(JComponent component) {
        follow(component, () -> component.setFont(editorFont()));
    }

    /**
     * Grey for text that only explains, in the look of the window rather than the editor.
     */
    static Color hint() {
        return lookColor("Label.disabledForeground", Color.GRAY);
    }

    /**
     * Red for a problem, in the look of the window.
     */
    static Color problem() {
        return lookColor("Actions.Red", new Color(0xDE595E));
    }

    /**
     * The colour of a link, in the look of the window.
     */
    static Color lookLink() {
        return lookColor("Component.linkColor", new Color(0x5B9EF4));
    }

    /**
     * The font of the editor, and of the panes drawn like it.
     */
    static Font editorFont() {
        if (editorFont == null) {
            editorFont = Fonts.font(editorChoice, IdeSettings.DEFAULT_EDITOR_FONT);
        }
        return editorFont;
    }

    /**
     * Makes the fonts the ones in use, without telling the components: the interface font is FlatLaf's default font
     * from now on, and the editor font is looked up when next needed.
     */
    private static void setFonts(FontChoice nextInterfaceFont, FontChoice nextEditorFont) {
        interfaceFont = nextInterfaceFont;
        editorChoice = nextEditorFont;
        editorFont = null;
        // Put among the developer's defaults, which a look does not override, so FlatLaf takes it over the system font.
        var font = Fonts.font(nextInterfaceFont, IdeSettings.DEFAULT_INTERFACE_FONT);
        UIManager.put("defaultFont", new FontUIResource(font));
        // Menus write their shortcuts in a font that has the symbols macOS writes keys with, which Roboto lacks.
        var keys = new FontUIResource(Fonts.forKeys(font));
        for (var menu : List.of("Menu", "MenuItem", "CheckBoxMenuItem", "RadioButtonMenuItem")) {
            UIManager.put(menu + ".acceleratorFont", keys);
        }
    }

    private static void checkInstalled(FontChoice font, FontChoice fallback, List<String> problems) {
        var why = Fonts.whyUnusable(font.family());
        if (why != null) {
            problems.add("The font " + font.family() + " " + why + "; " + fallback.family() + " is used");
        }
    }

    private static Color lookColor(String key, Color fallback) {
        var color = UIManager.getColor(key);
        return (color != null) ? color : fallback;
    }

    private static void setUpLook(boolean dark) {
        if (dark) {
            FlatDarkLaf.setup();
        } else {
            FlatLightLaf.setup();
        }
    }
}
