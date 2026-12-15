package decaf4j.views;

import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Window;

/**
 * Where decaf4j's windows (an IDE window opened from another, diff, merge, changes, history) open: on the monitor of the
 * window they were opened from, wherever it has been moved to, rather than on the primary monitor. A window is made for
 * that monitor's graphics configuration, not only moved there: with the OpenGL pipeline, a window made for one monitor
 * and placed on another before it is first shown takes the JVM down.
 */
final class Windows {

    private Windows() {
    }

    /**
     * The graphics configuration of the monitor the opener is on, to make a window with; null, the primary monitor's,
     * when there is no opener.
     */
    static GraphicsConfiguration configuration() {
        var opener = opener(null);
        if (opener == null) {
            return null;
        }
        var middle = new Point(opener.getX() + (opener.getWidth() / 2), opener.getY() + (opener.getHeight() / 2));
        for (var device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
            var configuration = device.getDefaultConfiguration();
            if (configuration.getBounds().contains(middle)) {
                return configuration;
            }
        }
        return opener.getGraphicsConfiguration();
    }

    /**
     * Centres {@code window}, made with {@link #configuration()} and not yet shown, over the window it is opened from,
     * kept within the monitor it was made for (which an opener across two monitors may be partly off).
     */
    static void centreOnOpener(Window window) {
        var opener = opener(window);
        if (opener == null) {
            window.setLocationRelativeTo(null);
            return;
        }
        var screen = window.getGraphicsConfiguration().getBounds();
        var x = opener.getX() + ((opener.getWidth() - window.getWidth()) / 2);
        var y = opener.getY() + ((opener.getHeight() - window.getHeight()) / 2);
        var maxX = Math.max(screen.x, screen.x + screen.width - window.getWidth());
        var maxY = Math.max(screen.y, screen.y + screen.height - window.getHeight());
        window.setLocation(Math.clamp(x, screen.x, maxX), Math.clamp(y, screen.y, maxY));
    }

    /**
     * The decaf4j window the user is in (an IDE window, or a window or dialog it opened), other than {@code window};
     * else an IDE window that is showing, as when a window opens once git has answered and the user has gone to
     * another program meanwhile; else null, for a diff or merge run from the command line, which then opens on the
     * primary monitor.
     */
    static Window opener(Window window) {
        var active = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
        if ((active != null) && (active != window) && active.isShowing()) {
            return active;
        }
        for (var frame : Frame.getFrames()) {
            if ((frame instanceof IdeFrame) && (frame != window) && frame.isShowing()) {
                return frame;
            }
        }
        return null;
    }
}
