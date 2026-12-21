package decaf4j.navigation;

import decaf4j.models.Pos;
import decaf4j.models.ProjectFiles;
import decaf4j.models.ProjectFolder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Go to Class: finds classes by what the user types of their names, as IntelliJ IDEA does. A name matches when the
 * typed letters run through it from the start of a word, jumping to the starts of later words as needed:
 * {@code SetDia}, {@code SD} and {@code sdi} all find {@code SettingsDialog}, and {@code Dialog} finds it too. A
 * {@code *} stands for any letters, and a name is also found by any part of it. Text before a last dot narrows the
 * classes to those whose package or folder has it: {@code views.Set}. The closest matches come first: the name itself,
 * then names it starts, then the rest; the project's classes before those of libraries, shorter names first.
 *
 * <p>Go to File finds files by their names the same way, a name's words also starting at a dot, a space and after
 * either: {@code IF.java} and {@code ide.java} find {@code IdeFrame.java}. There the text before a last slash narrows
 * the files to those whose folder has it ({@code views/Ide}), and a {@code :line} or {@code :line:column} at the end
 * says where to open the file.
 */
public final class ClassSearch {

    /**
     * A class that can be gone to.
     */
    public sealed interface Entry permits ProjectClass, LibraryClass, ProjectFile {

        String name();

        /**
         * Where the class is, as the list shows it after the name.
         */
        String detail();

        boolean inLibrary();
    }

    /**
     * A class, or a JavaScript function, in a file of the project; {@code detail} is the file's path in the project.
     */
    public value record ProjectClass(SymbolIndex.Symbol symbol, String detail) implements Entry {

        @Override
        public String name() {
            return symbol.name();
        }

        @Override
        public boolean inLibrary() {
            return false;
        }

        /**
         * Whether this is a function rather than a type.
         */
        public boolean isFunction() {
            return symbol.kind() == Declarations.Kind.METHOD;
        }
    }

    /**
     * A top-level type of a library or of the JDK; {@code detail} is its package and the library's name.
     */
    public value record LibraryClass(LibraryIndex.Type type, String detail) implements Entry {

        @Override
        public String name() {
            return type.simpleName();
        }

        @Override
        public boolean inLibrary() {
            return true;
        }
    }

    /**
     * A file of the project, for Go to File; {@code detail} is its folder's path in the project, empty for the project
     * folder itself, and {@code ignored} tells that the folder is one the project tree leaves out, such as build output.
     */
    public value record ProjectFile(Path file, String detail, boolean ignored) implements Entry {

        @Override
        public String name() {
            var name = file.getFileName();
            return (name == null) ? file.toString() : name.toString();
        }

        /**
         * Files in ignored folders come after the others, as library classes come after the project's.
         */
        @Override
        public boolean inLibrary() {
            return ignored;
        }
    }

    /**
     * A class that matched, the places in its name of the letters typed (for showing them), and how close the match
     * is, 0 for the closest.
     */
    public value record Match(Entry entry, List<Integer> positions, int rank) {
    }

    /**
     * The closest matches, at most as many as asked for, and how many classes matched in all.
     */
    public value record Result(List<Match> matches, int total) {
    }

    private static final int EXACT = 0;
    private static final int EXACT_IGNORING_CASE = 1;
    private static final int PREFIX = 2;
    private static final int PREFIX_IGNORING_CASE = 3;
    private static final int WORDS_FROM_START = 4;
    private static final int WORDS = 5;
    private static final int PART = 6;

    /**
     * A line, and a column after it, typed at the end of a file's name: {@code IdeFrame.java:120:5}.
     */
    private static final Pattern LINE_SUFFIX = Pattern.compile(":(\\d*)(?::(\\d*))?$");

    private static final Comparator<Match> CLOSEST_FIRST = Comparator.<Match>comparingInt(Match::rank)
        .thenComparing(match -> match.entry().inLibrary())
        .thenComparingInt(match -> match.entry().name().length())
        .thenComparing(match -> match.entry().name())
        .thenComparing(match -> match.entry().detail());

    private ClassSearch() {
    }

    /**
     * The classes to search: the project's, with their files' paths relative to {@code root}, then those of the
     * libraries, when {@code libraries} is not null.
     */
    public static List<Entry> entries(Path root, List<SymbolIndex.Symbol> classes, LibraryIndex libraries) {
        var entries = new ArrayList<Entry>();
        for (var symbol : classes) {
            var file = ((root != null) && symbol.file().startsWith(root)) ? root.relativize(symbol.file()) : symbol.file();
            entries.add(new ProjectClass(symbol, file.toString().replace('\\', '/')));
        }
        if (libraries != null) {
            for (var type : libraries.allTypes()) {
                var where = type.packageName().isEmpty() ? "" : type.packageName() + " — ";
                entries.add(new LibraryClass(type, where + libraries.label(type.library())));
            }
        }
        return entries;
    }

    /**
     * The files Go to File searches, from their paths: each with its folder's path relative to {@code root}, and whether
     * one of its folders is one the project tree leaves out.
     */
    public static List<Entry> files(Path root, List<Path> files) {
        var entries = new ArrayList<Entry>();
        for (var file : files) {
            var relative = file.startsWith(root) ? root.relativize(file) : file;
            var folder = relative.getParent();
            var ignored = false;
            if (folder != null) {
                for (var part : folder) {
                    if (ProjectFiles.isIgnored(part) || part.toString().equals(ProjectFolder.NAME)) {
                        ignored = true;
                        break;
                    }
                }
            }
            var detail = (folder == null) ? "" : folder.toString().replace('\\', '/');
            entries.add(new ProjectFile(file, detail, ignored));
        }
        return entries;
    }

    /**
     * The classes whose names match what was typed, closest first, at most {@code limit} of them. Nothing matches
     * empty text.
     */
    public static Result search(String query, List<Entry> entries, int limit) {
        var text = query.strip().replace(" ", "");
        var dot = text.lastIndexOf('.');
        return search(text.substring(dot + 1), (dot < 0) ? "" : text.substring(0, dot), entries, limit);
    }

    /**
     * The files whose names match what was typed, closest first, at most {@code limit} of them: the text before a last
     * slash narrows them to the folders that have it, and a line typed at the end is left out. Nothing matches empty
     * text.
     */
    public static Result searchFiles(String query, List<Entry> entries, int limit) {
        var text = LINE_SUFFIX.matcher(query.strip()).replaceFirst("").strip().replace('\\', '/');
        var slash = text.lastIndexOf('/');
        return search(text.substring(slash + 1), (slash < 0) ? "" : text.substring(0, slash), entries, limit);
    }

    /**
     * Search Everywhere: the classes and the files that match what was typed, closest first, at most {@code limit} of
     * them, each kind searched as Go to Class or Go to File searches it. A class comes before its own file when both
     * match as closely, the name typed whole being the class's.
     */
    public static Result searchEverywhere(String query, List<Entry> entries, int limit) {
        var classes = new ArrayList<Entry>();
        var files = new ArrayList<Entry>();
        for (var entry : entries) {
            (entry instanceof ProjectFile ? files : classes).add(entry);
        }
        var foundClasses = search(query, classes, limit);
        var foundFiles = searchFiles(query, files, limit);
        var matches = new ArrayList<Match>(foundClasses.matches());
        matches.addAll(foundFiles.matches());
        matches.sort(CLOSEST_FIRST);
        return new Result(
            List.copyOf(matches.subList(0, Math.min(limit, matches.size()))),
            foundClasses.total() + foundFiles.total()
        );
    }

    /**
     * Where Go to File opens the file found: the line, and the column, typed at the end of what was typed, counted
     * from 1 there and from 0 in the position; null when no line was typed.
     */
    public static Pos position(String query) {
        var matcher = LINE_SUFFIX.matcher(query.strip());
        if (!matcher.find() || matcher.group(1).isEmpty()) {
            return null;
        }
        var line = Math.max(0, Integer.parseInt(matcher.group(1)) - 1);
        var column = 0;
        if ((matcher.group(2) != null) && !matcher.group(2).isEmpty()) {
            column = Math.max(0, Integer.parseInt(matcher.group(2)) - 1);
        }
        return new Pos(line, column);
    }

    private static Result search(String pattern, String typedQualifier, List<Entry> entries, int limit) {
        var qualifier = typedQualifier.toLowerCase(Locale.ROOT);
        while (qualifier.startsWith("/")) {
            qualifier = qualifier.substring(1);
        }
        if (pattern.isEmpty() && qualifier.isEmpty()) {
            return new Result(List.of(), 0);
        }
        var matches = new ArrayList<Match>();
        for (var entry : entries) {
            if (!qualifier.isEmpty() && !where(entry).contains(qualifier)) {
                continue;
            }
            var match = pattern.isEmpty() ? new Match(entry, List.of(), PART) : match(pattern, entry);
            if (match != null) {
                matches.add(match);
            }
        }
        matches.sort(CLOSEST_FIRST);
        return new Result(List.copyOf(matches.subList(0, Math.min(limit, matches.size()))), matches.size());
    }

    /**
     * Where a class or file is, as text that a qualifier typed before a dot (a slash, for a file) is looked for in: a
     * class's file's folders or its package, separated by dots, or a file's folder, separated by slashes, in small
     * letters.
     */
    private static String where(Entry entry) {
        return switch (entry) {
            case ProjectFile file -> file.detail().toLowerCase(Locale.ROOT);
            case ProjectClass _, LibraryClass _ -> entry.detail().replace('/', '.').replace('\\', '.').toLowerCase(Locale.ROOT);
        };
    }

    /**
     * How a name matches what was typed, or null when it does not.
     */
    static Match match(String pattern, Entry entry) {
        var name = entry.name();
        if (!isSubsequence(pattern, name)) {
            return null;
        }
        if (!pattern.contains("*")) {
            if (name.equals(pattern)) {
                return new Match(entry, range(0, name.length()), EXACT);
            }
            if (name.equalsIgnoreCase(pattern)) {
                return new Match(entry, range(0, name.length()), EXACT_IGNORING_CASE);
            }
            if (name.startsWith(pattern)) {
                return new Match(entry, range(0, pattern.length()), PREFIX);
            }
            if (name.regionMatches(true, 0, pattern, 0, pattern.length())) {
                return new Match(entry, range(0, pattern.length()), PREFIX_IGNORING_CASE);
            }
        }
        var positions = words(pattern, name);
        if (positions != null) {
            return new Match(entry, positions, (!positions.isEmpty() && (positions.getFirst() == 0)) ? WORDS_FROM_START : WORDS);
        }
        if (!pattern.contains("*")) {
            var at = name.toLowerCase(Locale.ROOT).indexOf(pattern.toLowerCase(Locale.ROOT));
            if (at >= 0) {
                return new Match(entry, range(at, at + pattern.length()), PART);
            }
        }
        return null;
    }

    /**
     * The places of the typed letters in a name when they run through it from the starts of its words, or null. Each
     * letter follows the one before it, or starts a later word; a {@code *} skips any letters.
     */
    static List<Integer> words(String pattern, String name) {
        var starts = wordStarts(name);
        var positions = new int[pattern.length()];
        var failed = new boolean[pattern.length() + 1][name.length() + 1];
        if (!matchFrom(pattern, 0, name, 0, starts, positions, failed)) {
            return null;
        }
        var found = new ArrayList<Integer>();
        for (var i = 0; i < pattern.length(); i++) {
            if (pattern.charAt(i) != '*') {
                found.add(positions[i]);
            }
        }
        return found;
    }

    private static boolean matchFrom(String pattern,
                                     int p,
                                     String name,
                                     int n,
                                     boolean[] starts,
                                     int[] positions,
                                     boolean[][] failed) {
        if (p == pattern.length()) {
            return true;
        }
        if (failed[p][n]) {
            return false;
        }
        var c = pattern.charAt(p);
        if (c == '*') {
            for (var k = n; k <= name.length(); k++) {
                if (matchFrom(pattern, p + 1, name, k, starts, positions, failed)) {
                    return true;
                }
            }
        } else {
            // Right after the letter before (the first letter, at the start of the name; one after a *, wherever the *
            // ended), else at the start of a later word.
            if ((n < name.length()) && same(c, name.charAt(n))) {
                positions[p] = n;
                if (matchFrom(pattern, p + 1, name, n + 1, starts, positions, failed)) {
                    return true;
                }
            }
            for (var k = n + 1; k < name.length(); k++) {
                if (starts[k] && same(c, name.charAt(k))) {
                    positions[p] = k;
                    if (matchFrom(pattern, p + 1, name, k + 1, starts, positions, failed)) {
                        return true;
                    }
                }
            }
        }
        failed[p][n] = true;
        return false;
    }

    /**
     * Where the words of a name start: at its first letter, at a capital after a small letter or a digit, at the last
     * capital of a run followed by a small letter ({@code S} in {@code HTTPServer}), after {@code _}, {@code $} or
     * {@code -}, and at and after a dot or a space, which only files' names have.
     */
    static boolean[] wordStarts(String name) {
        var starts = new boolean[name.length()];
        for (var i = 0; i < name.length(); i++) {
            var c = name.charAt(i);
            if (i == 0) {
                starts[i] = true;
                continue;
            }
            var before = name.charAt(i - 1);
            var after = (i + 1 < name.length()) ? name.charAt(i + 1) : ' ';
            if ((c == '.') || (c == ' ')) {
                starts[i] = true;
            } else if ((before == '_') || (before == '$') || (before == '-') || (before == '.') || (before == ' ')) {
                starts[i] = Character.isLetterOrDigit(c);
            } else if (Character.isUpperCase(c)) {
                starts[i] = !Character.isUpperCase(before) || Character.isLowerCase(after);
            } else if (Character.isDigit(c)) {
                starts[i] = !Character.isDigit(before);
            }
        }
        return starts;
    }

    /**
     * Whether the typed letters appear in the name in order, ignoring case: a quick test before the real one.
     */
    private static boolean isSubsequence(String pattern, String name) {
        var n = 0;
        for (var p = 0; p < pattern.length(); p++) {
            var c = pattern.charAt(p);
            if (c == '*') {
                continue;
            }
            while ((n < name.length()) && !same(c, name.charAt(n))) {
                n++;
            }
            if (n == name.length()) {
                return false;
            }
            n++;
        }
        return true;
    }

    private static boolean same(char a, char b) {
        return (a == b) || (Character.toLowerCase(a) == Character.toLowerCase(b));
    }

    private static List<Integer> range(int from, int to) {
        var range = new ArrayList<Integer>();
        for (var i = from; i < to; i++) {
            range.add(i);
        }
        return range;
    }
}
