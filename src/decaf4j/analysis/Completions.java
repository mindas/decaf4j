package decaf4j.analysis;

import decaf4j.models.Pos;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What completion offers at a place: the start of the name being typed there (what a completion replaces runs from
 * {@code start} to the caret), what kind of place it is, the completions, unfiltered by what has been typed of the name
 * so far (the editor filters them as typing goes on), and where an import goes if one is added.
 */
public value record Completions(Pos start, Place place, List<Completion> items, ImportSpot importSpot) {

    /**
     * What kind of place the caret is at, which says what may be offered beyond what javac found there.
     */
    public enum Place {

        /**
         * After a dot or {@code ::}: only the members of what is before it.
         */
        MEMBER,

        /**
         * After {@code new}: a class, inserted with parentheses.
         */
        NEW,

        /**
         * Where only a type can go, as a declaration's type.
         */
        TYPE,

        /**
         * Anywhere else in code: names in scope, classes and keywords.
         */
        CODE,

        /**
         * In an import, or not in code at all (a comment, a string): nothing beyond what javac found.
         */
        OTHER
    }

    /**
     * Where an import line goes: before line {@code line}, after the last import, else after the package line (with a
     * blank line before it), else at the top (with a blank line after it).
     */
    public value record ImportSpot(int line, boolean blankBefore, boolean blankAfter) {

        private static final Pattern IMPORT = Pattern.compile("\\s*import\\s+[\\w.*\\s]+;.*");
        private static final Pattern PACKAGE = Pattern.compile("\\s*package\\s+[\\w.\\s]+;.*");

        /**
         * Where an import goes in a file of {@code lines}.
         */
        public static ImportSpot in(List<String> lines) {
            var lastImport = -1;
            var packageLine = -1;
            for (var i = 0; i < lines.size(); i++) {
                var line = lines.get(i);
                if (IMPORT.matcher(line).matches()) {
                    lastImport = i;
                } else if ((packageLine < 0) && PACKAGE.matcher(line).matches()) {
                    packageLine = i;
                } else if (line.contains("{")) {
                    break;
                }
            }
            if (lastImport >= 0) {
                return new ImportSpot(lastImport + 1, false, false);
            }
            if (packageLine >= 0) {
                return new ImportSpot(packageLine + 1, true, false);
            }
            return new ImportSpot(0, false, true);
        }

        /**
         * The text to insert before {@link #line} to import a class.
         */
        public String text(String qualifiedName) {
            return (blankBefore ? "\n" : "") + "import " + qualifiedName + ";\n" + (blankAfter ? "\n" : "");
        }
    }

    public Completions {
        items = List.copyOf(items);
    }
}
