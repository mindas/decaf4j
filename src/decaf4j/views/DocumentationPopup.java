package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.analysis.Documentation;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.Rectangle;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.SwingUtilities;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.View;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;

/**
 * Quick documentation beside a name in an editor, or beside code completion's list: a page in the editor's colours, whose
 * links go to the documentation of what they name, with buttons back and forward through what was read, and one that opens
 * the source. The editor keeps the keyboard, and hands it the keys that scroll.
 *
 * <p>Identity class: it is the popup on screen.
 */
final class DocumentationPopup {

    private static final int WIDTH = 620;
    private static final int LEAST_WIDTH = 260;
    private static final int HEIGHT = 380;

    /**
     * What Swing leaves out as it tells how large a page wants to be: its body's margins.
     */
    private static final int SLACK = 26;

    /**
     * What the popup asks of the window.
     */
    interface Actions {

        /**
         * Gets the documentation a link goes to; {@code done} gets it on the event dispatch thread, or null.
         */
        void follow(String key, Consumer<Documentation> done);

        /**
         * Opens the source of what is documented.
         */
        void openSource(Documentation documentation);
    }

    private final CodeEditor editor;
    private final Actions actions;
    private final JEditorPane page = new JEditorPane();
    private final JScrollPane scroll = new JScrollPane(page);
    private final JPanel panel = new JPanel(new BorderLayout());
    private final JButton back = button(Icons.BACK, "Back", () -> step(-1));
    private final JButton forward = button(Icons.FORWARD, "Forward", () -> step(1));
    private final JButton source = button(Icons.FILE_JAVA, "Open its source", this::openSource);
    private final Deque<Documentation> before = new ArrayDeque<>();
    private final Deque<Documentation> after = new ArrayDeque<>();
    private Popup popup;
    private Documentation shown;

    /**
     * Where it goes, on the screen: under or over this, or beside it.
     */
    private Rectangle anchor;
    private boolean beside;
    private boolean byMouse;

    DocumentationPopup(CodeEditor editor, Actions actions) {
        this.editor = editor;
        this.actions = actions;
        page.setEditable(false);
        page.setFocusable(false);
        page.putClientProperty(JEditorPane.W3C_LENGTH_UNITS, true);
        page.addHyperlinkListener(event -> {
            if (event.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                follow(event.getDescription());
            }
        });
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setFocusable(false);
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.add(back);
        buttons.add(forward);
        buttons.add(source);
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(buttons, BorderLayout.SOUTH);
    }

    /**
     * Shows the documentation of the name at {@code place}, in the editor's coordinates; {@code hover} when the mouse
     * rested on it, so that it goes when the mouse does.
     */
    void showAt(Rectangle place, Documentation documentation, boolean hover) {
        var corner = place.getLocation();
        SwingUtilities.convertPointToScreen(corner, editor);
        anchor = new Rectangle(corner, place.getSize());
        beside = false;
        byMouse = hover;
        open(documentation);
    }

    /**
     * Shows it beside a component, as code completion's list.
     */
    void showBeside(JComponent list, Documentation documentation) {
        anchor = new Rectangle(list.getLocationOnScreen(), list.getSize());
        beside = true;
        byMouse = false;
        open(documentation);
    }

    private void open(Documentation documentation) {
        before.clear();
        after.clear();
        load(documentation);
    }

    private void load(Documentation documentation) {
        shown = documentation;
        var kit = new HTMLEditorKit() {
            private final StyleSheet styles = styles();

            @Override
            public StyleSheet getStyleSheet() {
                return styles;
            }
        };
        page.setEditorKit(kit);
        page.setText("<html><body>" + documentation.html() + "</body></html>");
        page.setCaretPosition(0);
        page.setBackground(Theme.color(Key.CURRENT_LINE));
        panel.setBorder(BorderFactory.createLineBorder(Theme.color(Key.LINE_NUMBER)));
        back.setEnabled(!before.isEmpty());
        forward.setEnabled(!after.isEmpty());
        source.setEnabled(documentation.declaration() != null);
        place();
        SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
    }

    /**
     * The page's look, from the editor's colours and the fonts in use.
     */
    private static StyleSheet styles() {
        var styles = new StyleSheet();
        styles.addStyleSheet(new HTMLEditorKit().getStyleSheet());
        var font = Theme.interfaceFont();
        var code = Theme.editorFontChoice();
        var body = "body { font-family: \"%s\"; font-size: %dpx; margin: 8px 12px 8px 12px; color: %s; }";
        styles.addRule(body.formatted(font.family(), font.size(), css(Theme.color(Key.TEXT))));
        styles.addRule("code, pre, .signature { font-family: \"%s\"; font-size: %dpx; }".formatted(code.family(), font.size()));
        styles.addRule("pre { margin: 6px 0 6px 12px; }");
        styles.addRule("p { margin: 6px 0 0 0; }");
        styles.addRule("ul, ol { margin: 4px 0 4px 22px; }");
        styles.addRule("h1, h2, h3, h4 { font-size: 100%; margin: 8px 0 2px 0; }");
        styles.addRule("a { color: %s; text-decoration: none; }".formatted(css(Theme.color(Key.LINK))));
        styles.addRule(".where { color: %s; }".formatted(css(Theme.hint())));
        styles.addRule(".signature { margin: 4px 0 8px 0; }");
        styles.addRule(".note, .heading { color: %s; }".formatted(css(Theme.hint())));
        styles.addRule(".heading { margin: 10px 0 0 0; }");
        styles.addRule(".section { margin: 0 0 0 12px; }");
        styles.addRule(".keyword { color: %s; }".formatted(css(Theme.color(Key.KEYWORD))));
        styles.addRule(".annotation, .annotation a { color: %s; }".formatted(css(Theme.color(Key.ANNOTATION))));
        styles.addRule(".value { color: %s; }".formatted(css(Theme.color(Key.NUMBER))));
        styles.addRule(".deprecated { color: %s; }".formatted(css(Theme.color(Key.CONSOLE_ERROR))));
        return styles;
    }

    private static String css(Color color) {
        return "#%06x".formatted(color.getRGB() & 0xFFFFFF);
    }

    /**
     * Shows the page as large as it needs, up to a limit, where there is room for it.
     */
    private void place() {
        if (popup != null) {
            popup.hide();
        }
        // The width its longest line needs, then the height at that width.
        var root = page.getUI().getRootView(page);
        var insets = page.getInsets();
        root.setSize(Short.MAX_VALUE, Short.MAX_VALUE);
        var wide = Math.ceil(root.getPreferredSpan(View.X_AXIS)) + insets.left + insets.right + SLACK;
        var width = Math.clamp((long) wide, LEAST_WIDTH, WIDTH);
        root.setSize(width - insets.left - insets.right, Short.MAX_VALUE);
        var height = (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS)) + insets.top + insets.bottom + (SLACK / 2);
        page.setPreferredSize(new Dimension(width, height));
        var bar = (height > HEIGHT) ? scroll.getVerticalScrollBar().getPreferredSize().width : 0;
        scroll.setPreferredSize(new Dimension(width + bar, Math.min(HEIGHT, height)));
        var size = panel.getPreferredSize();
        var screen = editor.getGraphicsConfiguration().getBounds();
        var x = beside ? anchor.x + anchor.width + 2 : anchor.x;
        var y = beside ? anchor.y : anchor.y + anchor.height + 2;
        if (beside && (x + size.width > screen.x + screen.width)) {
            x = anchor.x - size.width - 2;
        }
        if (!beside && (y + size.height > screen.y + screen.height)) {
            y = anchor.y - size.height - 2;
        }
        x = Math.max(screen.x, Math.min(x, screen.x + screen.width - size.width));
        y = Math.max(screen.y, Math.min(y, screen.y + screen.height - size.height));
        popup = PopupFactory.getSharedInstance().getPopup(editor, panel, x, y);
        popup.show();
    }

    private void follow(String address) {
        if (address == null) {
            return;
        }
        if (address.startsWith(Documentation.LINK)) {
            var from = shown;
            actions.follow(address.substring(Documentation.LINK.length()), found -> {
                if ((found != null) && isShowing() && (shown == from)) {
                    before.push(from);
                    after.clear();
                    load(found);
                }
            });
            return;
        }
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            try {
                Desktop.getDesktop().browse(URI.create(address));
            } catch (IOException | IllegalArgumentException _) {
                // A page the browser cannot be asked for: the documentation stays.
            }
        }
    }

    private void step(int way) {
        var from = (way < 0) ? before : after;
        var to = (way < 0) ? after : before;
        if (!from.isEmpty()) {
            to.push(shown);
            load(from.pop());
        }
    }

    private void openSource() {
        var documentation = shown;
        hide();
        actions.openSource(documentation);
    }

    /**
     * Scrolls by lines, or by pages when {@code pages}.
     */
    void scroll(int by, boolean pages) {
        var bar = scroll.getVerticalScrollBar();
        bar.setValue(bar.getValue() + (by * (pages ? bar.getVisibleAmount() - 20 : 40)));
    }

    void hide() {
        if (popup != null) {
            popup.hide();
            popup = null;
        }
    }

    boolean isShowing() {
        return popup != null;
    }

    /**
     * Whether the mouse brought it up.
     */
    boolean isByMouse() {
        return byMouse;
    }

    /**
     * Whether the mouse is on it, on the name it is of, or between the two, so that it can be reached.
     */
    boolean isUnderMouse() {
        var pointer = MouseInfo.getPointerInfo();
        if ((pointer == null) || !panel.isShowing()) {
            return false;
        }
        var area = new Rectangle(panel.getLocationOnScreen(), panel.getSize());
        area.grow(6, 6);
        var name = new Rectangle(anchor);
        name.grow(4, 6);
        Point at = pointer.getLocation();
        return area.contains(at) || name.contains(at);
    }

    Documentation shown() {
        return shown;
    }

    JComponent view() {
        return panel;
    }

    /**
     * Follows a link as a click does, for tests.
     */
    void click(String address) {
        follow(address);
    }

    JButton backButton() {
        return back;
    }

    private static JButton button(Icon icon, String tip, Runnable action) {
        var button = new JButton(icon);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        button.setToolTipText(tip);
        button.setFocusable(false);
        button.addActionListener(_ -> action.run());
        return button;
    }
}
