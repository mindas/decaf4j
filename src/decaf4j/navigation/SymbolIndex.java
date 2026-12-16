package decaf4j.navigation;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import decaf4j.models.Document;
import decaf4j.models.ProjectFiles;
import decaf4j.syntax.Language;
import decaf4j.syntax.Lexer;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.ThreadFactory;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Gatherers;

/**
 * The project's declarations by name: every type, and every member of a type or of a file, so that
 * Ctrl+click can jump to a declaration in another file. Built in the background when a folder is opened, and updated
 * for a file when it is saved, reloaded, or changed on disk while not open.
 */
public final class SymbolIndex {

    /**
     * A declaration somewhere in the project; {@code topLevel} when it is at the top of its file, outside every type.
     */
    public value record Symbol(String name, Path file, int line, int column, Declarations.Kind kind, boolean topLevel) {
    }

    /**
     * What one indexing run found.
     */
    public value record Stats(int files, int symbols) {
    }

    private static final long MAX_FILE_SIZE = 1_000_000;

    /**
     * How many files are read at the same time; progress is reported after each such chunk.
     */
    private static final int CHUNK = 256;

    private final ListMultimap<String, Symbol> byName = ArrayListMultimap.create();
    private final ListMultimap<Path, Symbol> byFile = ArrayListMultimap.create();

    public synchronized void clear() {
        byName.clear();
        byFile.clear();
    }

    /**
     * Replaces everything indexed for this file.
     */
    public synchronized void put(Path file, List<Symbol> symbols) {
        for (var symbol : byFile.removeAll(file)) {
            byName.remove(symbol.name(), symbol);
        }
        byFile.putAll(file, symbols);
        for (var symbol : symbols) {
            byName.put(symbol.name(), symbol);
        }
    }

    /**
     * Indexes one file again as it is on disk now: a file that is gone, or that the index leaves out, loses its entries.
     */
    public void update(Path file) {
        put(file, read(file));
    }

    /**
     * Drops the entries of every file under a folder, after the folder was deleted.
     */
    public synchronized void removeUnder(Path folder) {
        for (var file : List.copyOf(byFile.keySet())) {
            if (file.startsWith(folder) && !file.equals(folder)) {
                put(file, List.of());
            }
        }
    }

    public synchronized List<Symbol> lookup(String name) {
        return List.copyOf(byName.get(name));
    }

    /**
     * What Go to Class lists: every type in the project, in every language, and the top-level functions of JavaScript
     * and TypeScript files, which often stand where another language would have a class.
     */
    public synchronized List<Symbol> classes() {
        var found = new ArrayList<Symbol>();
        for (var entry : byFile.asMap().entrySet()) {
            var javaScript = Language.forFile(entry.getKey()).isJavaScript();
            for (var symbol : entry.getValue()) {
                var function = javaScript && symbol.topLevel() && (symbol.kind() == Declarations.Kind.METHOD);
                if ((symbol.kind() == Declarations.Kind.TYPE) || function) {
                    found.add(symbol);
                }
            }
        }
        return found;
    }

    /**
     * Indexes every source file under the root, as {@link #indexProject(Path, BooleanSupplier, Consumer, ThreadFactory)}
     * does, on virtual threads.
     */
    public Stats indexProject(Path root, BooleanSupplier cancelled, Consumer<String> progress) {
        return indexProject(root, cancelled, progress, Thread.ofVirtual().factory());
    }

    /**
     * Indexes every source file under the root, skipping build output and VCS folders. Stops early when cancelled. The
     * files are read and lexed a chunk at a time, the chunk split into one part for each processor, each part on a
     * thread {@code threads} makes, and indexed in the order the folders list them.
     */
    public Stats indexProject(Path root, BooleanSupplier cancelled, Consumer<String> progress, ThreadFactory threads) {
        var finder = new Finder(root, cancelled);
        try {
            Files.walkFileTree(root, finder);
        } catch (IOException e) {
            progress.accept("Indexing stopped: " + e.getMessage());
        }
        var files = 0;
        var symbols = 0;
        for (var from = 0; (from < finder.found.size()) && !cancelled.getAsBoolean(); from += CHUNK) {
            var chunk = finder.found.subList(from, Math.min(finder.found.size(), from + CHUNK));
            List<List<Symbol>> read;
            try {
                read = readAll(chunk, threads);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                break;
            }
            for (var i = 0; i < chunk.size(); i++) {
                var found = read.get(i);
                if (found != null) {
                    put(chunk.get(i), found);
                    files++;
                    symbols += found.size();
                }
            }
            if (from + CHUNK < finder.found.size()) {
                progress.accept("Indexing… %,d files".formatted(files));
            }
        }
        return new Stats(files, symbols);
    }

    /**
     * The declarations of each file, in parts read at the same time, one for each processor; null for a file that could
     * not be read.
     */
    private static List<List<Symbol>> readAll(List<Path> files, ThreadFactory threads) throws InterruptedException {
        var processors = Runtime.getRuntime().availableProcessors();
        var size = Math.max(1, Math.ceilDiv(files.size(), processors));
        var parts = files.stream().gather(Gatherers.windowFixed(size)).toList();
        var joiner = StructuredTaskScope.Joiner.awaitAllSuccessfulOrThrow();
        try (var scope = StructuredTaskScope.open(joiner, configuration -> configuration.withThreadFactory(threads))) {
            var subtasks = new ArrayList<StructuredTaskScope.Subtask<List<List<Symbol>>>>();
            for (var part : parts) {
                subtasks.add(scope.fork(() -> part.stream().map(SymbolIndex::lex).toList()));
            }
            scope.join();
            var read = new ArrayList<List<Symbol>>();
            for (var subtask : subtasks) {
                read.addAll(subtask.get());
            }
            return read;
        } catch (ExecutionException e) {
            // lex catches what a file can throw, so this is a bug; it should not pass unseen.
            throw new IllegalStateException(e.getCause());
        }
    }

    /**
     * A file's declarations, or null when it cannot be read: gone, unreadable or binary.
     */
    private static List<Symbol> lex(Path file) {
        try {
            return extract(file, Document.splitLines(Document.readText(file).content()), Language.forFile(file));
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    /**
     * Lexes a file and returns the declarations worth indexing: types, and members of types or of the file itself.
     */
    public static List<Symbol> extract(Path file, List<String> lines, Language language) {
        var tokens = new ArrayList<int[]>(lines.size());
        var state = Lexer.NORMAL;
        for (var line : lines) {
            var result = Lexer.lexLine(line, state, language);
            tokens.add(result.tokens());
            state = result.endState();
        }
        var declarations = Declarations.scan(lines.size(), lines::get, tokens::get, language);
        var symbols = new ArrayList<Symbol>();
        for (var declaration : declarations.all()) {
            if ((declaration.kind == Declarations.Kind.TYPE) || declarations.isMember(declaration)) {
                var topLevel = declarations.isTopLevel(declaration);
                symbols.add(new Symbol(declaration.name, file, declaration.line, declaration.column, declaration.kind, topLevel));
            }
        }
        return symbols;
    }

    private static List<Symbol> read(Path file) {
        var language = Language.forFile(file);
        try {
            if (language.isPlain() || !Files.isRegularFile(file) || (Files.size(file) > MAX_FILE_SIZE)) {
                return List.of();
            }
            return extract(file, Document.splitLines(Document.readText(file).content()), language);
        } catch (IOException | RuntimeException _) {
            // Gone, unreadable or binary: left out of the index.
            return List.of();
        }
    }

    /**
     * Finds the files to index under a root: those of a language decaf4j lexes, not too large, outside build output and
     * VCS folders.
     *
     * <p>Identity class: a visitor, gathering the files as it walks.
     */
    private static final class Finder extends SimpleFileVisitor<Path> {

        private final Path root;
        private final BooleanSupplier cancelled;
        private final List<Path> found = new ArrayList<>();

        Finder(Path root, BooleanSupplier cancelled) {
            this.root = root;
            this.cancelled = cancelled;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
            if (cancelled.getAsBoolean()) {
                return FileVisitResult.TERMINATE;
            }
            if (!dir.equals(root) && ProjectFiles.isIgnored(dir)) {
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            if (cancelled.getAsBoolean()) {
                return FileVisitResult.TERMINATE;
            }
            if (!Language.forFile(file).isPlain() && (attributes.size() <= MAX_FILE_SIZE)) {
                found.add(file);
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException e) {
            return FileVisitResult.CONTINUE;
        }
    }
}
