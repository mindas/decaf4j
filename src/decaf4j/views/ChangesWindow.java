package decaf4j.views;

import decaf4j.git.ChangedFile;
import java.util.List;
import javax.swing.JFrame;
import javax.swing.WindowConstants;

/**
 * The files that differ between two revisions, such as a branch and HEAD, or a pull request's base and head, in a
 * window of their own. Double-click or Enter opens a file's diff.
 */
final class ChangesWindow extends JFrame {

    /**
     * Lists {@code files}, which differ between {@code from} (null for nothing, as before a root commit) and
     * {@code to}; the labels name the two sides in the diffs.
     */
    ChangesWindow(String title,
                  GitActions actions,
                  List<ChangedFile> files,
                  String from,
                  String to,
                  String fromLabel,
                  String toLabel) {
        this(title, actions::showFileDiff, files, from, to, fromLabel, toLabel);
    }

    /**
     * Lists the files as the other constructor does, opening their diffs with {@code opener}.
     */
    ChangesWindow(String title,
                  RevisionChangesView.DiffOpener opener,
                  List<ChangedFile> files,
                  String from,
                  String to,
                  String fromLabel,
                  String toLabel) {
        super(title + " — decaf4j", Windows.configuration());
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setIconImages(Logo.icons());
        var view = new RevisionChangesView(opener);
        view.show(title, null, files, from, to, fromLabel, toLabel);
        add(view);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        setSize(760, 520);
        Windows.centreOnOpener(this);
    }
}
