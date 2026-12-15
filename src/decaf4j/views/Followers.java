package decaf4j.views;

import com.google.common.collect.EnumMultiset;
import com.google.common.collect.Multiset;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.HierarchyEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;

/**
 * Components that follow a setting, such as the colour scheme or the keymap: each gives a function that takes the
 * setting as it is, which runs at once, and again whenever the setting changes, in every window. A component that is
 * in no window when the setting changes catches up when it is shown. All of it happens on the event thread.
 */
final class Followers {

    /**
     * A setting components follow.
     */
    enum Topic {
        THEME,
        KEYMAP
    }

    /**
     * Counts the changes of each setting, so a component can tell whether it missed one.
     */
    private static final Multiset<Topic> GENERATIONS = EnumMultiset.create(Topic.class);

    /**
     * What a component does when a setting changes, and the change it last did it for. An identity class: it is
     * updated in place, as a client property of one component.
     */
    private static final class Follower {

        private final List<Runnable> actions = new ArrayList<>();
        private int generation;
    }

    private Followers() {
    }

    /**
     * Has a component take a setting as it is now, and again whenever it changes.
     */
    static void follow(JComponent component, Topic topic, Runnable apply) {
        var property = property(topic);
        Follower follower;
        if (component.getClientProperty(property) instanceof Follower found) {
            follower = found;
        } else {
            follower = new Follower();
            component.putClientProperty(property, follower);
            component.addHierarchyListener(event -> {
                if (((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) && component.isShowing()) {
                    refresh(component, topic);
                }
            });
        }
        follower.actions.add(apply);
        follower.generation = generation(topic);
        apply.run();
    }

    /**
     * Tells the components of every window that follow a setting that it changed.
     */
    static void changed(Topic topic) {
        GENERATIONS.add(topic);
        for (var window : Window.getWindows()) {
            refreshAll(window, topic);
        }
    }

    private static int generation(Topic topic) {
        return GENERATIONS.count(topic);
    }

    private static String property(Topic topic) {
        return "decaf4j.follows." + topic;
    }

    private static void refreshAll(Component component, Topic topic) {
        if (component instanceof JComponent each) {
            refresh(each, topic);
        }
        if (component instanceof Container container) {
            for (var child : container.getComponents()) {
                refreshAll(child, topic);
            }
        }
    }

    private static void refresh(JComponent component, Topic topic) {
        if ((component.getClientProperty(property(topic)) instanceof Follower follower) && (follower.generation != generation(topic))) {
            follower.generation = generation(topic);
            for (var action : follower.actions) {
                action.run();
            }
        }
    }
}
