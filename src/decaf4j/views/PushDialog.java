package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.git.Commit;
import decaf4j.git.Outgoing;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.WindowConstants;

/**
 * What a push sends, before it is sent, as IntelliJ's Push dialog shows it: the branch, where it goes (and whether that
 * is a new branch there), the commits the remote does not have and the files they change. Selecting a commit shows
 * only its files; double-clicking a file opens its diff. When the remote branch has commits the local one does not, it
 * says that the push will be refused unless forced. Push (Ctrl+Enter, as in IntelliJ) sends exactly the commits listed,
 * and Force Push… overwrites the remote branch after asking.
 *
 * <p>It does not block the window, so that the diffs it opens can be used; pushing is refused when the branch moved
 * since the dialog listed its commits.
 */
final class PushDialog extends JDialog {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    static final String FORCE_QUESTION = "Overwrite the remote branch with yours?\n"
        + "This only goes ahead if nobody pushed to it since your last fetch (--force-with-lease).";

    private final GitActions actions;
    private final Outgoing outgoing;
    private final JLabel header = new JLabel();
    private final JLabel warning = new JLabel();
    private final RowTable<Commit> commits = new RowTable<>(List.of(
        new RowTable.Column<>("Commit", Commit::subject, 0),
        new RowTable.Column<>("Author", Commit::author, 120),
        new RowTable.Column<>("Date", commit -> LogView.DATE.format(commit.time()), 130),
        new RowTable.Column<>("", Commit::shortId, 75)
    ));
    private final RevisionChangesView files;
    private final JButton push = new JButton("Push");
    private final JButton forcePush = new JButton("Force Push…");

    /**
     * A dialog for pushing {@code outgoing}, with Force Push as its default button when {@code force}.
     */
    PushDialog(Window owner, GitActions actions, Outgoing outgoing, boolean force) {
        super(owner, "Push Commits", ModalityType.MODELESS);
        this.actions = actions;
        this.outgoing = outgoing;
        files = new RevisionChangesView(actions);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        header.setText(headerText(outgoing));
        if (outgoing.behind() > 0) {
            var them = (outgoing.behind() == 1) ? "it" : "them";
            var ahead = HTML.escape(outgoing.target()) + " has " + GitActions.count(outgoing.behind(), "commit") + " that "
                + HTML.escape(outgoing.branch()) + " does not (as of the last fetch)";
            var then = outgoing.commits().isEmpty()
                ? ": pull to bring " + them + " in."
                : ", so the push will be refused. Pull first, or force push to throw " + them + " away.";
            warning.setText("<html>" + ahead + then + "</html>");
            Theme.follow(warning, () -> warning.setForeground(Theme.problem()));
        }
        warning.setVisible(outgoing.behind() > 0);
        commits.setRows(outgoing.commits());
        commits.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showFiles();
            }
        });
        push.setEnabled(!outgoing.commits().isEmpty() || !outgoing.exists());
        forcePush.setEnabled(push.isEnabled() || (outgoing.behind() > 0));
        push.addActionListener(_ -> send(false));
        forcePush.addActionListener(_ -> send(true));
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        var main = force ? forcePush : push;
        getRootPane().setDefaultButton(main);
        DiffFrame.bindKey(getRootPane(), "ctrl ENTER", main::doClick);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        layOut(cancel);
        showFiles();
        setSize(1180, 600);
        setLocationRelativeTo(owner);
    }

    private void layOut(JButton cancel) {
        var top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setBorder(BorderFactory.createEmptyBorder(10, 10, 6, 10));
        top.add(header);
        top.add(warning);
        warning.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        var scroll = new JScrollPane(commits);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, scroll, files);
        split.setResizeWeight(0.62);
        split.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(forcePush);
        buttons.add(cancel);
        buttons.add(push);
        var content = new JPanel(new BorderLayout());
        content.add(top, BorderLayout.NORTH);
        content.add(split, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        setContentPane(content);
    }

    /**
     * What the push does, in a sentence or two.
     */
    private static String headerText(Outgoing outgoing) {
        var branch = "<b>" + HTML.escape(outgoing.branch()) + "</b>";
        var target = "<b>" + HTML.escape(outgoing.target()) + "</b>";
        var where = outgoing.exists() ? "" : ", a new branch on " + HTML.escape(outgoing.remote());
        if (outgoing.commits().isEmpty()) {
            if (outgoing.exists()) {
                return "<html><b>Nothing to push:</b> " + target + " has every commit of " + branch + ".</html>";
            }
            return "<html>Push " + branch + " to " + target + where + ". " + HTML.escape(outgoing.remote())
                + " has its commits already.</html>";
        }
        var count = GitActions.count(outgoing.commits().size(), "commit");
        var listed = outgoing.more() ? "more than " + count + " (the newest are listed)" : count;
        return "<html>Push <b>" + listed + "</b> from " + branch + " to " + target + where + ".</html>";
    }

    /**
     * Lists the files of the commit selected, or of all the commits when none or several are.
     */
    private void showFiles() {
        var selected = commits.selectedAll();
        if (selected.size() == 1) {
            var commit = selected.getFirst();
            actions.controller().read(this, repo -> repo.changes(commit), found -> {
                var parent = commit.parents().isEmpty() ? null : commit.parents().getFirst();
                var details = HTML.escape(commit.author()) + ", " + LogView.DATE.format(commit.time());
                files.show(commit.subject(), details, found, parent, commit.id(), (parent == null) ? "Empty" : "Parent", commit.shortId());
            });
            return;
        }
        // Read in turn with a selected commit's files, so that those of a commit selected before cannot come after.
        actions.controller().read(this, _ -> null, _ -> {
            var title = outgoing.commits().isEmpty() ? "No commits" : "All " + GitActions.count(outgoing.commits().size(), "commit");
            files.show(title, null, outgoing.files(), outgoing.base(), outgoing.head(), baseLabel(), outgoing.branch());
        });
    }

    /**
     * What to call the side the files are compared with: the remote branch, or what came before the first commit.
     */
    private String baseLabel() {
        if (outgoing.exists() || outgoing.commits().isEmpty()) {
            return outgoing.target();
        }
        return outgoing.commits().getLast().parents().isEmpty() ? "Empty" : "Before";
    }

    private void send(boolean force) {
        if (force) {
            var answer = JOptionPane.showConfirmDialog(this, FORCE_QUESTION, "Force Push", JOptionPane.OK_CANCEL_OPTION);
            if (answer != JOptionPane.OK_OPTION) {
                return;
            }
        }
        dispose();
        actions.push(outgoing, force);
    }

    /**
     * The header's and the warning's text, for tests.
     */
    String headerText() {
        return header.getText() + (warning.isVisible() ? " " + warning.getText() : "");
    }

    /**
     * The subjects of the commits listed, for tests.
     */
    List<String> commitSubjects() {
        return outgoing.commits().stream().map(Commit::subject).toList();
    }

    /**
     * The files listed, for tests.
     */
    List<String> fileLabels() {
        return files.fileLabels();
    }

    /**
     * The heading over the files, for tests.
     */
    String filesHeader() {
        return files.headerText();
    }

    /**
     * Selects the commit in a row, or none with -1, for tests.
     */
    void selectCommit(int row) {
        if (row < 0) {
            commits.clearSelection();
        } else {
            commits.setRowSelectionInterval(row, row);
        }
    }

    boolean canPush() {
        return push.isEnabled();
    }

    /**
     * Presses Push, for tests.
     */
    void pressPush() {
        push.doClick();
    }
}
