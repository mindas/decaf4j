package decaf4j.views;

import decaf4j.models.IdeSettings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * What decaf4j does with its settings before the first window opens.
 */
public final class Startup {

    private Startup() {
    }

    /**
     * Readies the fonts that come with decaf4j, before AWT starts: on macOS, they are made fonts of the system for
     * decaf4j, so that the symbols macOS writes keys with are drawn rather than boxes.
     */
    public static void registerFonts() {
        Fonts.registerWithSystem();
    }

    /**
     * Shows the decaf4j logo as the application's icon, in the macOS Dock and wherever else the desktop shows one in
     * place of Java's.
     */
    public static void setAppIcon() {
        Logo.useAsAppIcon();
    }

    /**
     * Puts the IDE's settings in use: the colour scheme they name, with its look for the window, the fonts and the
     * keymap. Returns what went wrong reading them, one line each; what cannot be read or used is left at its default.
     */
    public static List<String> applySettings() {
        var problems = new ArrayList<String>();
        var settings = IdeSettings.DEFAULT;
        try {
            settings = IdeSettings.load();
        } catch (IOException e) {
            problems.add(e.getMessage() + " (the default settings are used)");
        }
        Theme.setUp(settings, problems);
        Keymap.setUp(settings, problems);
        CodeStyles.setUp(settings);
        EditorTab.preferPreview(settings.preview());
        return problems;
    }
}
