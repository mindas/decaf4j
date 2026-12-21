package decaf4j.views;

import java.awt.Component;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.KeyEvent;
import javax.swing.SwingUtilities;

/**
 * Shift pressed twice, as IntelliJ IDEA opens Search Everywhere with: two taps of Shift alone, the second begun soon
 * after the first ended, in a window. A tap is Shift pressed and let go with no other key in between and without being
 * held long, so typing capitals, Shift with another key or holding Shift to select does not count. The keys still go
 * where they would have gone.
 */
final class DoubleShift implements KeyEventDispatcher {

    /**
     * How long Shift may be held for a tap, in milliseconds.
     */
    private static final long LONGEST_TAP = 400;

    /**
     * How long after the first tap ends the second may begin, in milliseconds: the system's double-click time, else
     * half a second.
     */
    private static final long INTERVAL = interval();

    private final Window window;
    private final Runnable action;

    /**
     * Whether Shift is down, and when it went down; whether nothing else was pressed since.
     */
    private boolean down;
    private long downAt;
    private boolean alone;

    /**
     * When the last tap ended, or -1 when there is none the next could follow.
     */
    private long tapEndedAt = -1;

    private DoubleShift(Window window, Runnable action) {
        this.window = window;
        this.action = action;
    }

    /**
     * Calls {@code action} when Shift is pressed twice in {@code window}, until it is {@link #remove removed}.
     */
    static DoubleShift install(Window window, Runnable action) {
        var doubleShift = new DoubleShift(window, action);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(doubleShift);
        return doubleShift;
    }

    void remove() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(this);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (!inWindow(event.getComponent())) {
            reset();
            return false;
        }
        var shift = event.getKeyCode() == KeyEvent.VK_SHIFT;
        switch (event.getID()) {
            case KeyEvent.KEY_PRESSED -> {
                if (!shift) {
                    reset();
                } else if (!down) {
                    // A held key repeats its presses; only the first counts.
                    down = true;
                    downAt = event.getWhen();
                    alone = true;
                    if ((tapEndedAt >= 0) && ((downAt - tapEndedAt) > INTERVAL)) {
                        tapEndedAt = -1;
                    }
                }
            }
            case KeyEvent.KEY_RELEASED -> {
                if (shift && down) {
                    down = false;
                    var tap = alone && ((event.getWhen() - downAt) <= LONGEST_TAP);
                    if (!tap) {
                        tapEndedAt = -1;
                    } else if (tapEndedAt >= 0) {
                        tapEndedAt = -1;
                        // After the key has gone where it was going.
                        SwingUtilities.invokeLater(action);
                    } else {
                        tapEndedAt = event.getWhen();
                    }
                }
            }
            default -> {
            }
        }
        return false;
    }

    private void reset() {
        alone = false;
        tapEndedAt = -1;
    }

    /**
     * Whether a key went to the window itself, not to a dialog or popup over it, which may have a double Shift of its own.
     */
    private boolean inWindow(Component component) {
        var target = (component instanceof Window own) ? own : SwingUtilities.getWindowAncestor(component);
        return target == window;
    }

    private static long interval() {
        try {
            if (Toolkit.getDefaultToolkit().getDesktopProperty("awt.multiClickInterval") instanceof Integer millis) {
                return Math.clamp(millis, 250, 800);
            }
        } catch (RuntimeException _) {
            // A headless toolkit has no desktop properties.
        }
        return 500;
    }
}
