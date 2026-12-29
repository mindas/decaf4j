package decaf4j.debug;

import java.util.List;

/**
 * What came of putting changed classes into a running program: the classes reloaded, those it has not loaded yet, and why
 * the JVM refused them all, or null when it did not.
 */
public value record Reload(List<String> reloaded, List<String> notLoaded, String refused) {

    public Reload {
        reloaded = List.copyOf(reloaded);
        notLoaded = List.copyOf(notLoaded);
    }
}
