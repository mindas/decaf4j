package decaf4j.views;

import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.Window;

/**
 * Where decaf4j's windows (an IDE window opened from another, diff, merge, changes, history) open: on the monitor of the
 * window they were opened from, wherever it has been moved to, rather than on the primary monitor. The first window
 * opens on the monitor decaf4j was started from. A window is made for that monitor's graphics configuration, not only
 * moved there: with the OpenGL pipeline, a window made for one monitor and placed on another before it is first shown
 * takes the JVM down.
 */
final class Windows {

    /**
     * The middle of the window decaf4j was started from (the terminal), as "x,y" in the display's own pixels; run.sh sets
     * it on X11.
     */
    private static final String STARTED_AT = "decaf4j.startedAt";

    private Windows() {
    }

    /**
     * The graphics configuration of the monitor the opener is on, to make a window with; without an opener, that of the
     * monitor decaf4j was started from, or null, the primary monitor's, when that isn't known.
     */
    static GraphicsConfiguration configuration() {
        var opener = opener(null);
        if (opener == null) {
            return startConfiguration();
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
     * The graphics configuration of the monitor decaf4j was started from: the one its terminal is on, when run.sh could
     * tell, else the one the mouse pointer is on, else null.
     */
    private static GraphicsConfiguration startConfiguration() {
        var startedAt = System.getProperty(STARTED_AT, "");
        if (startedAt.matches("-?\\d{1,6},-?\\d{1,6}")) {
            var comma = startedAt.indexOf(',');
            var x = Integer.parseInt(startedAt.substring(0, comma));
            var y = Integer.parseInt(startedAt.substring(comma + 1));
            for (var device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                var configuration = device.getDefaultConfiguration();
                // Java's coordinates are the display's pixels divided by the monitor's scale.
                var scale = configuration.getDefaultTransform();
                if (configuration.getBounds().contains(x / scale.getScaleX(), y / scale.getScaleY())) {
                    return configuration;
                }
            }
        }
        var pointer = MouseInfo.getPointerInfo();
        return (pointer == null) ? null : pointer.getDevice().getDefaultConfiguration();
    }

    /**
     * Centres {@code window}, made with {@link #configuration()} and not yet shown, over the window it is opened from,
     * kept within the monitor it was made for (which an opener across two monitors may be partly off); without an opener,
     * in the middle of that monitor.
     */
    static void centreOnOpener(Window window) {
        var opener = opener(window);
        var screen = window.getGraphicsConfiguration().getBounds();
        var over = (opener == null) ? screen : opener.getBounds();
        var x = over.x + ((over.width - window.getWidth()) / 2);
        var y = over.y + ((over.height - window.getHeight()) / 2);
        var maxX = Math.max(screen.x, screen.x + screen.width - window.getWidth());
        var maxY = Math.max(screen.y, screen.y + screen.height - window.getHeight());
        window.setLocation(Math.clamp(x, screen.x, maxX), Math.clamp(y, screen.y, maxY));
    }

    /**
     * The decaf4j window the user is in (an IDE window, or a window or dialog it opened), other than {@code window};
     * else an IDE window that is showing, as when a window opens once git has answered and the user has gone to
     * another program meanwhile; else null, for the first window, or a diff or merge run from the command line, which
     * then opens on the monitor decaf4j was started from.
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
