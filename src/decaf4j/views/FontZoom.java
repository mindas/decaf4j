package decaf4j.views;

import decaf4j.models.IdeSettings;
import decaf4j.models.IdeSettings.FontChoice;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Font;
import java.awt.Frame;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.MouseWheelEvent;
import java.io.IOException;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Ctrl+mouse wheel (Cmd+wheel on a Mac) makes the fonts bigger or smaller, as in a browser, and as IntelliJ IDEA does
 * with "Change font size with Ctrl+Mouse Wheel" on: over the editor and the panes drawn like it (consoles, result
 * grids), the editor font; over the rest of a window, the interface font. Wheel up, away from the user, makes the font
 * bigger, one point a notch. The new size is kept in the IDE settings, as Settings › Fonts keeps it, once the wheel
 * stops.
 *
 * <p>It works in decaf4j's windows (the IDE's, diff and merge windows), not in dialogs, where the wheel scrolls as
 * always. The event is caught before any component sees it, so the pane under the mouse does not scroll as well.
 */
final class FontZoom {

    /**
     * The modifier keys that matter: with others held as well, the wheel does what it does without this.
     */
    private static final int MODIFIERS =
        InputEvent.SHIFT_DOWN_MASK | InputEvent.CTRL_DOWN_MASK | InputEvent.META_DOWN_MASK | InputEvent.ALT_DOWN_MASK |
            InputEvent.ALT_GRAPH_DOWN_MASK;

    /**
     * How long after the last notch the size is kept in the settings.
     */
    private static final int SAVE_DELAY_MS = 600;

    /**
     * The client property that marks a component zooming its own content with Ctrl+wheel, as a plan diagram does;
     * over it the fonts stay as they are.
     */
    static final String ZOOMS_ITSELF = "decaf4j.zoomsItself";

    private static boolean installed;

    /**
     * The wheel's turn not yet made into notches, as a touchpad turns it a fraction at a time.
     */
    private static double turned;

    private static Timer saving;

    /**
     * The window the wheel last zoomed in, told when the size cannot be kept.
     */
    private static Window lastWindow;

    private FontZoom() {
    }

    /**
     * Starts catching Ctrl+wheel in every window, once however often it is called.
     */
    static void install() {
        if (installed) {
            return;
        }
        installed = true;
        Toolkit.getDefaultToolkit().addAWTEventListener(FontZoom::dispatched, AWTEvent.MOUSE_WHEEL_EVENT_MASK);
    }

    /**
     * Whether the wheel turned with these modifier keys held zooms: Ctrl alone, or Cmd alone on a Mac.
     */
    static boolean zooms(int modifiersEx, boolean mac) {
        var zoomKey = mac ? InputEvent.META_DOWN_MASK : InputEvent.CTRL_DOWN_MASK;
        return (modifiersEx & MODIFIERS) == zoomKey;
    }

    /**
     * Whether the component under the mouse is drawn in the editor font: it, or one it is in, is, up to the scroll pane
     * it is in, whose view decides for the pane's scroll bars and headers too.
     */
    static boolean overEditorFont(Component component) {
        var editorFont = Theme.editorFont();
        for (var at = component; (at != null) && !(at instanceof Window); at = at.getParent()) {
            if (at instanceof JScrollPane scroll) {
                var view = scroll.getViewport().getView();
                return (view != null) && sameFace(view.getFont(), editorFont);
            }
            if (sameFace(at.getFont(), editorFont)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Makes the editor font, or the interface font, bigger by some points, or smaller by a negative number, within the
     * sizes the settings allow, and has the settings keep it shortly.
     */
    static void zoom(boolean editor, int points) {
        var interfaceFont = Theme.interfaceFont();
        var editorFont = Theme.editorFontChoice();
        if (editor) {
            editorFont = editorFont.withSize(editorFont.size() + points);
        } else {
            interfaceFont = interfaceFont.withSize(interfaceFont.size() + points);
        }
        if (interfaceFont.equals(Theme.interfaceFont()) && editorFont.equals(Theme.editorFontChoice())) {
            return;
        }
        Theme.useFonts(interfaceFont, editorFont);
        if (saving == null) {
            saving = new Timer(SAVE_DELAY_MS, _ -> save());
            saving.setRepeats(false);
        }
        saving.restart();
    }

    /**
     * Keeps the sizes in use in the settings now, if the wheel changed them and they are not kept yet; for tests.
     */
    static void saveNow() {
        if ((saving != null) && saving.isRunning()) {
            saving.stop();
            save();
        }
    }

    private static void dispatched(AWTEvent event) {
        if (!(event instanceof MouseWheelEvent wheel) ||
            wheel.isConsumed() ||
            !zooms(wheel.getModifiersEx(), DefaultKeymap.current() == DefaultKeymap.MACOS)) {
            return;
        }
        var source = wheel.getComponent();
        var window = (source instanceof Window own) ? own : SwingUtilities.getWindowAncestor(source);
        if (!(window instanceof Frame)) {
            return;
        }
        var under = SwingUtilities.getDeepestComponentAt(source, wheel.getX(), wheel.getY());
        if (under == null) {
            under = source;
        }
        for (var at = under; at != null; at = at.getParent()) {
            if ((at instanceof JComponent component) && Boolean.TRUE.equals(component.getClientProperty(ZOOMS_ITSELF))) {
                return;
            }
        }
        wheel.consume();
        lastWindow = window;
        turned += wheel.getPreciseWheelRotation();
        var notches = (int) turned;
        if (notches == 0) {
            return;
        }
        turned -= notches;
        zoom(overEditorFont(under), -notches);
    }

    private static void save() {
        try {
            IdeSettings.load()
                .withInterfaceFont(Theme.interfaceFont())
                .withEditorFont(Theme.editorFontChoice())
                .save();
        } catch (IOException e) {
            if (lastWindow instanceof IdeFrame frame) {
                frame.showMessage("Cannot keep the font size: " + e.getMessage());
            }
        }
    }

    private static boolean sameFace(Font font, Font editorFont) {
        return (font != null) && font.getFamily().equals(editorFont.getFamily()) && (font.getSize() == editorFont.getSize());
    }
}
