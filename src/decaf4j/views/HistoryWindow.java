package decaf4j.views;

import java.awt.BorderLayout;
import javax.swing.JFrame;
import javax.swing.WindowConstants;

/**
 * The commits that changed one file; double-click shows what a commit did to it.
 */
final class HistoryWindow extends JFrame {

    HistoryWindow(GitActions actions, String path) {
        super("History of " + path + " — decaf4j", Windows.configuration());
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setIconImages(Logo.icons());
        var log = new LogView(actions, path);
        add(log, BorderLayout.CENTER);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        setSize(1000, 560);
        Windows.centreOnOpener(this);
        log.reloadIfStale();
    }
}
