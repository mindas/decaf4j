package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.analysis.ParameterInfo;
import decaf4j.analysis.ParameterInfo.Choice;
import decaf4j.models.Pos;
import decaf4j.views.ColorScheme.Key;
import java.awt.Color;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSeparator;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.SwingUtilities;

/**
 * What a call being typed takes, over its line in an editor: a row for each method it may be of, with the parameter the
 * caret is at in bold; those the arguments do not fit are faint; and under them what the first one's documentation says of
 * that parameter. The editor keeps the keyboard and has it follow the caret.
 *
 * <p>Identity class: it is the popup on screen.
 */
final class ParameterPopup {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();
    private static final int MAX_ROWS = 12;
    private static final int DOCUMENTATION_WIDTH = 460;
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");

    private final CodeEditor editor;
    private final JPanel panel = new JPanel();
    private Popup popup;
    private ParameterInfo info;
    private int index;

    ParameterPopup(CodeEditor editor) {
        this.editor = editor;
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setFocusable(false);
    }

    void show(ParameterInfo shown) {
        info = shown;
        index = shown.index();
        place();
    }

    /**
     * Marks another parameter, as the caret goes to another argument; returns whether it is another.
     */
    boolean setIndex(int argument) {
        if (argument == index) {
            return false;
        }
        index = argument;
        place();
        return true;
    }

    /**
     * Where the {@code (} of the call it is about is.
     */
    Pos open() {
        return info.open();
    }

    boolean isShowing() {
        return popup != null;
    }

    void hide() {
        if (popup != null) {
            popup.hide();
            popup = null;
        }
    }

    private void place() {
        hide();
        panel.removeAll();
        panel.setBackground(Theme.color(Key.CURRENT_LINE));
        panel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.color(Key.LINE_NUMBER)),
            BorderFactory.createEmptyBorder(3, 8, 3, 8)
        ));
        for (var choice : info.choices().subList(0, Math.min(MAX_ROWS, info.choices().size()))) {
            panel.add(label("<nobr>" + row(choice) + "</nobr>"));
        }
        if (info.choices().size() > MAX_ROWS) {
            panel.add(label(colored("and " + (info.choices().size() - MAX_ROWS) + " more", Theme.hint())));
        }
        var documentation = documentation();
        if (documentation != null) {
            var line = new JSeparator();
            line.setAlignmentX(JComponent.LEFT_ALIGNMENT);
            panel.add(line);
            // As wide as it is, up to a width it is wrapped at.
            var text = colored(documentation, Theme.hint());
            var plain = label(text);
            panel.add((plain.getPreferredSize().width <= DOCUMENTATION_WIDTH) ? plain :
                label("<div style=\"width: " + (DOCUMENTATION_WIDTH * 3 / 4) + "px\">" + text + "</div>"));
        }
        var size = panel.getPreferredSize();
        var at = editor.pointAt(info.open());
        var point = new Point(at.x, editor.topOf(info.open().line()) - size.height - 2);
        var visible = editor.getVisibleRect();
        if (point.y < visible.y - size.height) {
            // The call starts above what is shown: over the caret's line.
            point.y = editor.topOf(editor.caret().line()) - size.height - 2;
        }
        SwingUtilities.convertPointToScreen(point, editor);
        var screen = editor.getGraphicsConfiguration().getBounds();
        point.x = Math.max(screen.x, Math.min(point.x, screen.x + screen.width - size.width));
        if (point.y < screen.y) {
            // No room above: under the line, where code completion's list would go.
            point.y += size.height + editor.lineHeight() + 4;
        }
        popup = PopupFactory.getSharedInstance().getPopup(editor, panel, point.x, point.y);
        popup.show();
    }

    private JLabel label(String html) {
        var label = new JLabel("<html>" + html + "</html>");
        label.setFont(editor.getFont());
        label.setForeground(Theme.color(Key.TEXT));
        label.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        return label;
    }

    private String row(Choice choice) {
        if (choice.parameters().isEmpty()) {
            return colored("no parameters", choice.fits() ? Theme.color(Key.TEXT) : Theme.hint());
        }
        var current = choice.parameterAt(index);
        var parts = new ArrayList<String>();
        for (var i = 0; i < choice.parameters().size(); i++) {
            var parameter = choice.parameters().get(i);
            var text = HTML.escape((parameter.type() + " " + parameter.name()).strip());
            parts.add((i == current) ? "<b>" + text + "</b>" : text);
        }
        var text = String.join(", ", parts);
        return colored(choice.deprecated() ? "<strike>" + text + "</strike>" : text, choice.fits() ? Theme.color(Key.TEXT) : Theme.hint());
    }

    /**
     * What the first method's documentation says of the parameter the caret is at, or null.
     */
    private String documentation() {
        var first = info.choices().getFirst();
        var at = first.parameterAt(index);
        var html = (at < 0) ? null : first.parameters().get(at).documentation();
        // Without its links, which cannot be followed here.
        return ((html == null) || html.isBlank()) ? null : html.replaceAll("</?a\\b[^>]*>", "");
    }

    private static String colored(String html, Color color) {
        return "<font color=\"#%06x\">%s</font>".formatted(color.getRGB() & 0xFFFFFF, html);
    }

    /**
     * The rows as text, the current parameter in square brackets, for tests.
     */
    List<String> rows() {
        return info.choices().stream()
            .map(this::row)
            .map(row -> row.replace("<b>", "[").replace("</b>", "]"))
            .map(row -> TAGS.matcher(row).replaceAll(""))
            .toList();
    }

    JComponent view() {
        return panel;
    }
}
