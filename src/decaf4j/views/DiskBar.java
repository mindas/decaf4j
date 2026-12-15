package decaf4j.views;

import decaf4j.models.DiskState;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;

/**
 * The bar above an editor that says its file changed on disk when the editor cannot simply take the change: the editor
 * has changes of its own not saved, the file is no longer text, or it was deleted. It offers what can be done: take the
 * file as it is on disk, compare it with the editor, keep the editor's text (which a save then writes over the file), or
 * close the tab.
 */
final class DiskBar extends JPanel {

    /**
     * What the buttons do.
     */
    interface Actions {

        /**
         * Replaces the editor's text with the file's, as it is on disk now.
         */
        void reload();

        /**
         * Shows the file on disk beside the editor's text.
         */
        void compare();

        /**
         * Keeps the editor's text: a save writes it over the file without asking.
         */
        void keep(DiskState.Change change);

        void close();
    }

    private static final Color WARNING = new Color(0xE8742B);

    private final JLabel message = new JLabel();
    private final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
    private Actions actions;
    private DiskState.Change shown;

    /**
     * A change the user chose to keep their text over, so it is not shown again while the file stays that way.
     */
    private DiskState.Change dismissed;

    DiskBar() {
        super(new BorderLayout(8, 0));
        message.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
        add(message, BorderLayout.CENTER);
        buttons.setOpaque(false);
        add(buttons, BorderLayout.EAST);
        Theme.follow(this, () -> {
            var background = Theme.color(Key.BACKGROUND);
            setBackground(mix(background, WARNING, 0.28));
            setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, WARNING),
                BorderFactory.createEmptyBorder(4, 6, 4, 6)
            ));
        });
        setVisible(false);
    }

    void setActions(Actions actions) {
        this.actions = actions;
    }

    /**
     * Shows a change to the file, unless it is the one shown or one the user kept their text over.
     */
    void show(String name, DiskState.Change change) {
        if (change.equals(shown) || change.equals(dismissed)) {
            return;
        }
        shown = change;
        buttons.removeAll();
        switch (change) {
            case DiskState.Changed(_, var text, _) when text != null -> {
                message.setText(name + " changed on disk, and has changes here that are not saved.");
                addButton("Reload from Disk", () -> actions.reload());
                addButton("Compare", () -> actions.compare());
                addButton("Keep Mine", () -> keep());
            }
            case DiskState.Changed(_, _, var problem) -> {
                message.setText(name + " changed on disk and cannot be shown as text: " + problem + ".");
                addButton("Keep Mine", () -> keep());
                addButton("Close Tab", () -> actions.close());
            }
            case DiskState.Deleted() -> {
                message.setText(name + " was deleted on disk. Saving writes it again.");
                addButton("Keep", () -> keep());
                addButton("Close Tab", () -> actions.close());
            }
            case DiskState.Unchanged _ -> {
                clear();
                return;
            }
        }
        setVisible(true);
        revalidate();
        repaint();
    }

    /**
     * Hides the bar: the editor and the file agree again.
     */
    void clear() {
        shown = null;
        dismissed = null;
        setVisible(false);
    }

    private void keep() {
        var kept = shown;
        clear();
        dismissed = kept;
        actions.keep(kept);
    }

    private void addButton(String text, Runnable action) {
        var button = new JButton(text);
        button.setFocusable(false);
        button.addActionListener(_ -> action.run());
        buttons.add(button);
    }

    private static Color mix(Color base, Color tint, double amount) {
        return new Color(
            (int) Math.round((base.getRed() * (1 - amount)) + (tint.getRed() * amount)),
            (int) Math.round((base.getGreen() * (1 - amount)) + (tint.getGreen() * amount)),
            (int) Math.round((base.getBlue() * (1 - amount)) + (tint.getBlue() * amount))
        );
    }

    /**
     * The change shown, or null, for tests.
     */
    DiskState.Change shown() {
        return isVisible() ? shown : null;
    }

    String message() {
        return message.getText();
    }

    /**
     * The buttons' labels, for tests.
     */
    List<String> buttonLabels() {
        var labels = new ArrayList<String>();
        for (var component : buttons.getComponents()) {
            labels.add(((JButton) component).getText());
        }
        return labels;
    }

    /**
     * Presses a button by its label, for tests.
     */
    void press(String label) {
        for (var component : buttons.getComponents()) {
            if ((component instanceof JButton button) && button.getText().equals(label)) {
                button.doClick();
                return;
            }
        }
        throw new IllegalArgumentException("No button " + label + " in " + buttonLabels());
    }
}
