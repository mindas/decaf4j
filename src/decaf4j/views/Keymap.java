package decaf4j.views;

import decaf4j.models.IdeSettings;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.swing.JComponent;
import javax.swing.KeyStroke;

/**
 * The keys of each {@link IdeAction}: its defaults, which are IntelliJ IDEA's (see {@link DefaultKeymap}), or the keys
 * the user gave it in the Keymap settings. The settings file holds only the actions whose keys differ from their
 * defaults, so the defaults of a later version reach the rest.
 *
 * <p>The keymap {@linkplain #current() in use} changes everywhere at once: components that bind keys to actions take
 * them in a function given to {@link #follow}, which runs again whenever another keymap is put in use.
 */
value record Keymap(Map<IdeAction, List<KeyStroke>> keys) {

    private static Keymap current = defaults();

    Keymap {
        var copy = new EnumMap<IdeAction, List<KeyStroke>>(IdeAction.class);
        for (var action : IdeAction.values()) {
            copy.put(action, List.copyOf(keys.getOrDefault(action, List.of())));
        }
        keys = Map.copyOf(copy);
    }

    /**
     * Every action with its default keys: those of IntelliJ IDEA's keymap for this system.
     */
    static Keymap defaults() {
        return defaults(DefaultKeymap.current());
    }

    /**
     * Every action with its keys in one of IntelliJ IDEA's keymaps.
     */
    static Keymap defaults(DefaultKeymap keymap) {
        var keys = new EnumMap<IdeAction, List<KeyStroke>>(IdeAction.class);
        for (var action : IdeAction.values()) {
            keys.put(action, defaultKeys(keymap, action));
        }
        return new Keymap(keys);
    }

    /**
     * The defaults with the keys a settings file gives actions; adds a line to {@code problems} for each key that cannot
     * be read. Actions this version does not have are left out: a later version wrote them.
     */
    static Keymap of(Map<String, List<String>> overrides, List<String> problems) {
        var keymap = defaults();
        for (var entry : overrides.entrySet()) {
            var action = IdeAction.byId(entry.getKey());
            if (action == null) {
                continue;
            }
            var keys = new ArrayList<KeyStroke>();
            for (var text : entry.getValue()) {
                var key = parse(text);
                if (key == null) {
                    problems.add("\"" + text + "\" in the keymap, for " + entry.getKey() + ", is not a key");
                } else if (!keys.contains(key)) {
                    keys.add(key);
                }
            }
            keymap = keymap.with(action, keys);
        }
        return keymap;
    }

    /**
     * Puts the keymap the settings give in use, before the first window opens; adds what cannot be read to
     * {@code problems}.
     */
    static void setUp(IdeSettings settings, List<String> problems) {
        use(of(settings.keymap(), problems));
    }

    static Keymap current() {
        return current;
    }

    /**
     * Puts a keymap in use, in every window at once.
     */
    static void use(Keymap keymap) {
        current = keymap;
        Followers.changed(Followers.Topic.KEYMAP);
    }

    /**
     * Has a component bind its keys now, and again whenever another keymap is put in use.
     */
    static void follow(JComponent component, Runnable apply) {
        Followers.follow(component, Followers.Topic.KEYMAP, apply);
    }

    /**
     * {@code text} with the first key of an action in the keymap in use after it, in parentheses, as tooltips show
     * them: {@code Stop (Ctrl+F2)}; {@code text} alone when the action has no key.
     */
    static String withKey(String text, IdeAction action) {
        var keys = current.keys(action);
        return keys.isEmpty() ? text : text + " (" + text(keys.getFirst()) + ")";
    }

    /**
     * Gives a component a tooltip naming an action's first key, {@code before} it and {@code after} it, kept up to date
     * as the keymap changes.
     */
    static void tooltip(JComponent component, IdeAction action, String before, String after) {
        follow(component, () -> component.setToolTipText(withKey(before, action) + after));
    }

    List<KeyStroke> keys(IdeAction action) {
        return keys.get(action);
    }

    Keymap with(IdeAction action, List<KeyStroke> newKeys) {
        var copy = new EnumMap<IdeAction, List<KeyStroke>>(keys);
        copy.put(action, newKeys);
        return new Keymap(copy);
    }

    /**
     * The actions other than {@code action} that have {@code key} where {@code action} works too.
     */
    List<IdeAction> clashes(IdeAction action, KeyStroke key) {
        var found = new ArrayList<IdeAction>();
        for (var other : IdeAction.values()) {
            if ((other != action) && other.scope().overlaps(action.scope()) && keys(other).contains(key)) {
                found.add(other);
            }
        }
        return found;
    }

    /**
     * The actions whose keys differ from their defaults, by name, with their keys as the settings file holds them.
     */
    Map<String, List<String>> overrides() {
        var overrides = new TreeMap<String, List<String>>();
        for (var action : IdeAction.values()) {
            if (!keys(action).equals(defaultKeys(action))) {
                overrides.put(action.id(), keys(action).stream().map(Keymap::stored).toList());
            }
        }
        return overrides;
    }

    static List<KeyStroke> defaultKeys(IdeAction action) {
        return defaultKeys(DefaultKeymap.current(), action);
    }

    private static List<KeyStroke> defaultKeys(DefaultKeymap keymap, IdeAction action) {
        var keys = new ArrayList<KeyStroke>();
        for (var text : keymap.keys(action)) {
            var key = parse(text);
            if (key == null) {
                throw new IllegalStateException("The default key of " + action.id() + " is not a key: " + text);
            }
            keys.add(key);
        }
        return keys;
    }

    /**
     * A key written as {@code KeyStroke.getKeyStroke(String)} reads it, such as {@code ctrl shift F10}; null when the
     * text is not a key that is pressed.
     */
    static KeyStroke parse(String text) {
        if (text == null) {
            return null;
        }
        var key = KeyStroke.getKeyStroke(text.strip());
        if ((key == null) || (key.getKeyEventType() != KeyEvent.KEY_PRESSED) || (key.getKeyCode() == KeyEvent.VK_UNDEFINED)) {
            return null;
        }
        return key;
    }

    /**
     * A key as the settings file holds it, such as {@code ctrl shift F10}.
     */
    static String stored(KeyStroke key) {
        return key.toString().replace("pressed ", "");
    }

    /**
     * A key as people read it, such as {@code Ctrl+Shift+F10}.
     */
    static String text(KeyStroke key) {
        var modifiers = InputEvent.getModifiersExText(key.getModifiers());
        var name = KeyEvent.getKeyText(key.getKeyCode());
        return modifiers.isEmpty() ? name : modifiers + "+" + name;
    }

    /**
     * Keys as people read them, separated by commas.
     */
    static String text(List<KeyStroke> keys) {
        return String.join(", ", keys.stream().map(Keymap::text).toList());
    }

    /**
     * Whether a key press is only a modifier, which starts a key rather than being one.
     */
    static boolean isModifier(int keyCode) {
        return switch (keyCode) {
            case KeyEvent.VK_SHIFT, KeyEvent.VK_CONTROL, KeyEvent.VK_ALT, KeyEvent.VK_META, KeyEvent.VK_ALT_GRAPH -> true;
            default -> false;
        };
    }
}
