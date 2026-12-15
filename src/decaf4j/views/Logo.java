package decaf4j.views;

import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Taskbar;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.Icon;
import javax.swing.ImageIcon;

/**
 * The decaf4j logo, loaded from the PNGs that assets/logo/generate.py renders into resources/decaf4j.
 */
final class Logo {

    private static final int[] ICON_SIZES = {16, 24, 32, 48, 64, 128, 256};

    private Logo() {
    }

    /**
     * The app icon in every size there is, for the window manager to pick from.
     */
    static List<Image> icons() {
        var icons = new ArrayList<Image>();
        for (var size : ICON_SIZES) {
            var image = load("icon-" + size + ".png");
            if (image != null) {
                icons.add(image);
            }
        }
        return icons;
    }

    /**
     * Makes the largest icon the application's own, where the desktop shows one apart from the windows' icons (the
     * Dock on macOS, which otherwise shows Java's icon). Does nothing where there is no such icon or no screen.
     */
    static void useAsAppIcon() {
        if (GraphicsEnvironment.isHeadless() || !Taskbar.isTaskbarSupported()) {
            return;
        }
        var taskbar = Taskbar.getTaskbar();
        var icons = icons();
        if (icons.isEmpty() || !taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) {
            return;
        }
        try {
            taskbar.setIconImage(icons.getLast());
        } catch (UnsupportedOperationException | SecurityException _) {
            // The window icons are still set, which is all some desktops show.
        }
    }

    /**
     * The mug and wordmark for the welcome page, with a double-size copy for high-density screens. Null when the
     * images are missing.
     */
    static Icon welcome() {
        var normal = load("welcome@1x.png");
        var sharp = load("welcome@2x.png");
        if ((normal == null) || (sharp == null)) {
            return null;
        }
        return new ImageIcon(new BaseMultiResolutionImage(normal, sharp));
    }

    private static BufferedImage load(String name) {
        var url = Logo.class.getResource("/decaf4j/" + name);
        if (url == null) {
            return null;
        }
        try {
            return ImageIO.read(url);
        } catch (IOException _) {
            return null;
        }
    }
}
