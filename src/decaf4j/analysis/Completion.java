package decaf4j.analysis;

/**
 * One thing code completion offers: {@code name} is what typing filters on; {@code label} is shown (a method with its
 * parameters, as {@code print(String text)}), with {@code detail} beside it (a type, or a class's package);
 * {@code insert} replaces the name typed so far, and the caret goes {@code caret} characters into it (between a method's
 * parentheses when it takes arguments). A lower {@code rank} comes first among equally good matches: locals, then the
 * members of the class itself, then inherited ones, then types and keywords. {@code importName}, when not null, is a
 * class to import with it; {@code key}, when not null, names it for its documentation ({@link Documentation#key}).
 */
public value record Completion(String name,
                               String label,
                               String detail,
                               Kind kind,
                               String insert,
                               int caret,
                               int rank,
                               String importName,
                               String key) {

    /**
     * A completion without documentation.
     */
    public Completion(String name, String label, String detail, Kind kind, String insert, int caret, int rank, String importName) {
        this(name, label, detail, kind, insert, caret, rank, importName, null);
    }

    /**
     * What kind of thing it is, shown as a letter beside it.
     */
    public enum Kind {
        LOCAL("v"),
        FIELD("f"),
        METHOD("m"),
        TYPE("c"),
        PACKAGE("p"),
        KEYWORD("k");

        private final String letter;

        Kind(String letter) {
            this.letter = letter;
        }

        public String letter() {
            return letter;
        }
    }

    /**
     * How well a name matches what has been typed of it: 0 when it starts with it, case and all; 1 when it does but
     * for case; 2 when the typed letters start its words in order ({@code gT} for {@code getText}, {@code AL} for
     * {@code ArrayList}); -1 when it does not match. Nothing typed matches every name.
     */
    public static int match(String name, String typed) {
        if (name.startsWith(typed)) {
            return 0;
        }
        if (name.regionMatches(true, 0, typed, 0, typed.length())) {
            return 1;
        }
        return humps(name, typed) ? 2 : -1;
    }

    /**
     * Whether the typed letters run along the name, each either following the last or starting a word of the name (an
     * upper-case letter, or one after {@code _}); the first must start the name.
     */
    private static boolean humps(String name, String typed) {
        if (typed.isEmpty() || name.isEmpty() || (Character.toLowerCase(name.charAt(0)) != Character.toLowerCase(typed.charAt(0)))) {
            return false;
        }
        var at = 1;
        for (var i = 1; i < typed.length(); i++) {
            var wanted = typed.charAt(i);
            var next = (at < name.length()) && (Character.toLowerCase(name.charAt(at)) == Character.toLowerCase(wanted));
            if (next && !Character.isUpperCase(wanted)) {
                at++;
                continue;
            }
            var found = false;
            for (var j = at; j < name.length(); j++) {
                var wordStart = Character.isUpperCase(name.charAt(j)) || (name.charAt(j - 1) == '_');
                if (wordStart && (Character.toLowerCase(name.charAt(j)) == Character.toLowerCase(wanted))) {
                    at = j + 1;
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * The same completion, importing a class with it.
     */
    public Completion withImport(String qualifiedName) {
        return new Completion(name, label, detail, kind, insert, caret, rank, qualifiedName, key);
    }
}
