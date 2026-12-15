package decaf4j.views;

import decaf4j.diff.LineMap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Scrolls diff panes together. One pane is the centre; every other pane has a map from the centre's lines to its own.
 * Whichever pane the user scrolls, the matching line of every other pane is brought to the middle of its view.
 */
final class ScrollLink {

    private value record Follower(DiffPane pane, Supplier<LineMap> fromCenter) {
    }

    private final DiffPane center;
    private final List<Follower> followers = new ArrayList<>();
    private boolean syncing;

    ScrollLink(DiffPane center) {
        this.center = center;
        center.viewport().addChangeListener(_ -> moved(null));
    }

    /**
     * Adds a pane, with a supplier of the current map from the centre's lines to the pane's.
     */
    ScrollLink follow(DiffPane pane, Supplier<LineMap> fromCenter) {
        var follower = new Follower(pane, fromCenter);
        followers.add(follower);
        pane.viewport().addChangeListener(_ -> moved(follower));
        return this;
    }

    /**
     * Brings the other panes in line with a pane that moved: the centre when {@code source} is null.
     */
    private void moved(Follower source) {
        if (syncing) {
            return;
        }
        syncing = true;
        try {
            double line;
            if (source == null) {
                line = center.middleLine();
            } else {
                line = source.fromCenter().get().unmap(source.pane().middleLine());
                center.centerOn(line);
            }
            for (var follower : followers) {
                if (follower != source) {
                    follower.pane().centerOn(follower.fromCenter().get().map(line));
                }
            }
        } finally {
            syncing = false;
        }
    }
}
