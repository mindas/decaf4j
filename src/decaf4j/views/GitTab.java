package decaf4j.views;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

/**
 * A tab of the git panel that shows data read from the repository. It is read again when the repository changes,
 * but only while it is the tab on screen; otherwise it is marked stale and read when it is next shown.
 */
abstract sealed class GitTab extends JPanel permits LogView, BranchesView, StashesView, PullRequestsView {

    private boolean stale = true;

    GitTab() {
        super(new BorderLayout());
    }

    /**
     * Reads the tab's data from the repository, in the background.
     */
    abstract void reload();

    /**
     * Tells whether the tab follows changes to the repository; pull requests, which live on GitHub, do not.
     */
    boolean followsRepository() {
        return true;
    }

    final void markStale() {
        stale = true;
    }

    final void reloadIfStale() {
        if (stale) {
            stale = false;
            reload();
        }
    }

    /**
     * Lays the tab out as a row of buttons above a table.
     */
    final void layOut(JComponent table, JComponent... buttons) {
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        bar.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        for (var button : buttons) {
            bar.add(button);
        }
        add(bar, BorderLayout.NORTH);
        var scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(scroll, BorderLayout.CENTER);
    }
}
