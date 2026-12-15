package decaf4j.views;

import decaf4j.database.ConnectionProfile;
import decaf4j.database.PasswordStorage;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;

/**
 * Asks for a connection's password, saying whose it is, why it is asked again when the server refused the last one, and
 * what will be done with it.
 */
final class PasswordPrompt {

    private PasswordPrompt() {
    }

    /**
     * The password typed, or null when the user gave up. Call on the event thread.
     */
    static String ask(Component owner, ConnectionProfile profile, String problem) {
        var field = new JPasswordField(24);
        var panel = new JPanel(new BorderLayout(0, 6));
        var text = new JPanel(new GridLayout(0, 1, 0, 2));
        if ((problem != null) && !problem.isBlank()) {
            var said = new JLabel(problem);
            said.setForeground(Theme.problem());
            text.add(said);
        }
        var who = profile.user().isBlank() ? profile.displayName() : profile.user() + " on " + profile.displayName();
        text.add(new JLabel("Password for " + who + ":"));
        panel.add(text, BorderLayout.NORTH);
        panel.add(field, BorderLayout.CENTER);
        panel.add(new JLabel(note(profile.passwordStorage())), BorderLayout.SOUTH);
        var pane = new JOptionPane(panel, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
        var dialog = pane.createDialog(SwingUtilities.getWindowAncestor(owner), "Connect to " + profile.displayName());
        dialog.addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowGainedFocus(WindowEvent event) {
                field.requestFocusInWindow();
            }
        });
        dialog.setVisible(true);
        dialog.dispose();
        if (!((pane.getValue() instanceof Integer chosen) && (chosen == JOptionPane.OK_OPTION))) {
            return null;
        }
        return new String(field.getPassword());
    }

    private static String note(PasswordStorage storage) {
        return switch (storage) {
            case NONE, ASK -> "It is not kept: it is asked for at each connection.";
            case SESSION -> "It is kept in memory until decaf4j closes.";
            case SAVED -> "It is saved in decaf4j's config folder (not encrypted), never in the project.";
        };
    }
}
