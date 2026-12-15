package decaf4j.models;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Find in Files, one file at a time: which files of a folder are searched, and what a {@link TextSearch} finds in one,
 * line by line. The folders the project tree leaves out (build output, dependencies, tool state) are left out here too,
 * and so are decaf4j's own {@code .decaf4j} folder, binary files and files over {@link #MAX_FILE_SIZE}.
 */
public final class FileSearch {

    /**
     * The largest file searched, in bytes.
     */
    public static final long MAX_FILE_SIZE = 10_000_000;

    /**
     * Where a match is in its file: from {@code start} up to, not including, {@code end}, which may be on a later line.
     */
    public value record Hit(Pos start, Pos end) {
    }

    /**
     * A line with the matches that start on it, in order, and, when a search replaces, what each is replaced with
     * ({@code replacements} is empty when it only finds).
     */
    public value record LineHits(int line, String text, List<Hit> hits, List<String> replacements) {

        public LineHits {
            hits = List.copyOf(hits);
            replacements = List.copyOf(replacements);
        }

        public LineHits(int line, String text, List<Hit> hits) {
            this(line, text, hits, List.of());
        }

        /**
         * What a match is replaced with, or null when the search only finds.
         */
        public String replacement(int index) {
            return replacements.isEmpty() ? null : replacements.get(index);
        }
    }

    /**
     * What replacing matches in a file's text does: the text from {@code start} to {@code end} becomes {@code text},
     * which replaced {@code count} matches.
     */
    public value record Replacement(Pos start, Pos end, String text, int count) {
    }

    /**
     * The matches in one file, by line.
     */
    public value record FileHits(Path file, List<LineHits> lines) {

        public FileHits {
            lines = List.copyOf(lines);
        }

        public int count() {
            var count = 0;
            for (var line : lines) {
                count += line.hits().size();
            }
            return count;
        }

        /**
         * The first {@code count} matches, or all of them when there are no more.
         */
        public FileHits first(int count) {
            var kept = new ArrayList<LineHits>();
            var left = count;
            for (var line : lines) {
                if (left <= 0) {
                    break;
                }
                var taken = Math.min(left, line.hits().size());
                var replacements = line.replacements().isEmpty() ? List.<String>of() : line.replacements().subList(0, taken);
                kept.add(new LineHits(line.line(), line.text(), line.hits().subList(0, taken), replacements));
                left -= taken;
            }
            return new FileHits(file, kept);
        }
    }

    /**
     * Which files to search, by name: patterns separated by commas, such as {@code *.java, *.kt}, in the glob syntax of
     * {@link java.nio.file.FileSystem#getPathMatcher}. A pattern with a {@code /} is matched against the path from the
     * folder searched (as {@code src/**}{@code /*.java}), else against the file's name; one starting with {@code !}
     * leaves files out. No patterns means every file.
     */
    public value record FileMask(String text) {

        public FileMask {
            text = (text == null) ? "" : text.strip();
        }

        /**
         * Why the mask is not one, or null when it is.
         */
        public String problem() {
            try {
                matchers(true);
                matchers(false);
                return null;
            } catch (IllegalArgumentException e) {
                return "Not a file mask: " + e.getMessage().lines().findFirst().orElse("");
            }
        }

        /**
         * Tells whether a file, given by its path from the folder searched, is searched. A mask that is not one matches
         * nothing.
         */
        public boolean matches(Path relative) {
            try {
                return matcher().test(relative);
            } catch (IllegalArgumentException _) {
                return false;
            }
        }

        /**
         * The mask, made ready to test many files. Throws {@link IllegalArgumentException} when it is not a mask.
         */
        public Predicate<Path> matcher() {
            var included = matchers(true);
            var excluded = matchers(false);
            return relative -> {
                for (var matcher : excluded) {
                    if (matcher.matches(relative)) {
                        return false;
                    }
                }
                if (included.isEmpty()) {
                    return true;
                }
                for (var matcher : included) {
                    if (matcher.matches(relative)) {
                        return true;
                    }
                }
                return false;
            };
        }

        private List<Matcher> matchers(boolean including) {
            var matchers = new ArrayList<Matcher>();
            for (var part : patterns(text)) {
                var pattern = part.strip();
                var excluding = pattern.startsWith("!");
                if (excluding) {
                    pattern = pattern.substring(1).strip();
                }
                if (pattern.isEmpty() || (excluding == including)) {
                    continue;
                }
                var byPath = pattern.contains("/");
                matchers.add(new Matcher(FileSystems.getDefault().getPathMatcher("glob:" + pattern), byPath));
            }
            return matchers;
        }

        /**
         * The patterns of a mask: split at commas, but not those inside braces, as in {@code *.{java,kt}}.
         */
        private static List<String> patterns(String text) {
            var patterns = new ArrayList<String>();
            var depth = 0;
            var start = 0;
            for (var i = 0; i < text.length(); i++) {
                var c = text.charAt(i);
                if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth = Math.max(0, depth - 1);
                } else if ((c == ',') && (depth == 0)) {
                    patterns.add(text.substring(start, i));
                    start = i + 1;
                }
            }
            patterns.add(text.substring(start));
            return patterns;
        }

        private value record Matcher(PathMatcher matcher, boolean byPath) {

            boolean matches(Path relative) {
                var name = relative.getFileName();
                return byPath ? matcher.matches(relative) : ((name != null) && matcher.matches(name));
            }
        }
    }

    private FileSearch() {
    }

    /**
     * The files of a folder that a mask lets in, in the order of their paths, leaving out the folders the project tree
     * leaves out, {@code .decaf4j}, and files over {@link #MAX_FILE_SIZE}. Stops early, with what it has, when
     * {@code cancelled} says so. Throws {@link IllegalArgumentException} when the mask is not one, and
     * {@link IOException} when the folder is not there.
     */
    public static List<Path> files(Path folder, FileMask mask, BooleanSupplier cancelled) throws IOException {
        if (!Files.isDirectory(folder)) {
            throw new IOException("there is no such folder");
        }
        var files = new ArrayList<Path>();
        var accepts = mask.matcher();
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                if (cancelled.getAsBoolean()) {
                    return FileVisitResult.TERMINATE;
                }
                var leftOut = ProjectFiles.isIgnored(dir) || dir.getFileName().toString().equals(ProjectFolder.NAME);
                if (!dir.equals(folder) && leftOut) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && (attributes.size() <= MAX_FILE_SIZE) && accepts.test(folder.relativize(file))) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        return files;
    }

    /**
     * Reads a file's lines as the editor would, or null when it is binary or cannot be read.
     */
    public static List<String> read(Path file) {
        try {
            return Document.splitLines(Document.readText(file).content());
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    /**
     * What a search finds in a file's lines, at most {@code limit} matches; null when it finds nothing.
     */
    public static FileHits search(Path file, List<String> lines, TextSearch search, int limit) {
        return search(file, lines, search, limit, null);
    }

    /**
     * What a search finds in a file's lines, at most {@code limit} matches, with what each is replaced with when
     * {@code replace} is not null; null when it finds nothing. Throws {@link IllegalArgumentException} as
     * {@link TextSearch#replacement} does.
     */
    public static FileHits search(Path file, List<String> lines, TextSearch search, int limit, String replace) {
        var offsets = LineOffsets.of(lines);
        var text = offsets.text();
        var matches = search.find(text, limit);
        if (matches.isEmpty()) {
            return null;
        }
        var found = new ArrayList<LineHits>();
        var line = -1;
        var hits = new ArrayList<Hit>();
        var replacements = new ArrayList<String>();
        for (var match : matches) {
            var hit = new Hit(offsets.pos(match.start()), offsets.pos(match.end()));
            if ((hit.start().line() != line) && !hits.isEmpty()) {
                found.add(new LineHits(line, lines.get(line), hits, replacements));
                hits.clear();
                replacements.clear();
            }
            line = hit.start().line();
            hits.add(hit);
            if (replace != null) {
                replacements.add(search.replacement(text, match, replace));
            }
        }
        found.add(new LineHits(line, lines.get(line), hits, replacements));
        return new FileHits(file, found);
    }

    /**
     * Replaces matches a search found in a file's lines, as one change from the first of them to the end of the last.
     * Throws {@link IllegalArgumentException}, saying why, when one of them is no longer there (the text changed since
     * the search) or the replacement cannot be made.
     */
    public static Replacement replace(List<String> lines, List<Hit> hits, TextSearch search, String replace) {
        if (hits.isEmpty()) {
            throw new IllegalArgumentException("There is nothing to replace");
        }
        var offsets = LineOffsets.of(lines);
        var text = offsets.text();
        var sorted = new ArrayList<>(hits);
        sorted.sort((a, b) -> Integer.compare(offsets.offset(a.start()), offsets.offset(b.start())));
        var first = offsets.offset(sorted.getFirst().start());
        var result = new StringBuilder();
        var at = first;
        for (var hit : sorted) {
            var start = offsets.offset(hit.start());
            var end = offsets.offset(hit.end());
            var placed = offsets.pos(start).equals(hit.start()) && offsets.pos(end).equals(hit.end());
            if (!placed || (start < at)) {
                throw new IllegalArgumentException("The text changed: search again");
            }
            result.append(text, at, start).append(search.replacement(text, new TextSearch.Match(start, end), replace));
            at = end;
        }
        return new Replacement(offsets.pos(first), offsets.pos(at), result.toString(), sorted.size());
    }

    /**
     * Replaces matches a search found in a file that is not open, and writes it, keeping its charset, byte order mark
     * and line separator. Returns how many were replaced. Throws {@link IllegalArgumentException} as {@link #replace}
     * does, and {@link IOException} when the file cannot be read or written, or its charset cannot hold the new text.
     */
    public static int replaceInFile(Path file, List<Hit> hits, TextSearch search, String replace) throws IOException {
        var document = Document.load(file);
        var replacement = replace(document.lines(), hits, search, replace);
        document.replace(replacement.start(), replacement.end(), replacement.text(), replacement.start());
        document.save(file);
        return replacement.count();
    }
}
