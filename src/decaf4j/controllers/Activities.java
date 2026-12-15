package decaf4j.controllers;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The work a controller is doing in the background that the user may be waiting on, such as importing a build,
 * indexing the project, a git command, Find Usages, or analysing a file and finding what implements it, for the window to
 * show that something is going on. Work the user does not wait on, such as reading the git status for the file colours,
 * is not reported. Work that ends quickly is not shown, so reporting it costs nothing.
 *
 * <p>Identity class: it is the shared, changing list that the controller's threads add to and the window listens to.
 */
public final class Activities {

    /**
     * One piece of work, running until it is closed; closing it again does nothing.
     *
     * <p>Identity class: two activities with the same label are both running, and each ends on its own.
     */
    public static final class Activity implements AutoCloseable {

        private final Activities owner;
        private final String label;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Activity(Activities owner, String label) {
            this.owner = owner;
            this.label = label;
        }

        public String label() {
            return label;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                owner.running.remove(this);
                owner.changed();
            }
        }
    }

    private final List<Activity> running = new CopyOnWriteArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /**
     * Reports work that starts now, said in a few words ("Importing the sbt build"); it runs until the activity returned
     * is closed.
     */
    public Activity start(String label) {
        var activity = new Activity(this, label);
        running.add(activity);
        changed();
        return activity;
    }

    /**
     * {@code work}, reported as running while it runs, not while it waits for a thread.
     */
    public Runnable during(String label, Runnable work) {
        return () -> {
            try (var _ = start(label)) {
                work.run();
            }
        };
    }

    /**
     * The labels of the work running, oldest first.
     */
    public List<String> running() {
        return running.stream().map(Activity::label).toList();
    }

    /**
     * Has {@code listener} told whenever work starts or ends; it is called on the thread that started or ended it.
     */
    public void onChange(Runnable listener) {
        listeners.add(listener);
    }

    private void changed() {
        for (var listener : listeners) {
            listener.run();
        }
    }
}
