package decaf4j.navigation;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import decaf4j.models.Library;
import decaf4j.models.Location;
import decaf4j.models.Pos;
import decaf4j.syntax.Language;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

/**
 * The types the project's libraries and its JDK declare, by name, read from the entry lists of their sources jars
 * (the JDK's {@code lib/src.zip}, laid out by module, is read as one), or for a library without sources, of its jar.
 * Nothing is unpacked until a file is opened: then that one file is copied out of its sources jar into the cache,
 * read-only, so it can be opened like any other file. A class from a library without sources opens as a
 * {@link ClassOutline} of it, written to the cache in the same way.
 */
public final class LibraryIndex {

    private static final Set<String> SOURCE_EXTENSIONS = Set.of(".java", ".kt", ".scala", ".groovy");

    /**
     * A package a module exports to every module, in its module-info.java; one exported {@code to} some modules is not.
     */
    private static final Pattern EXPORTS = Pattern.compile("^\\s*exports\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    /**
     * How much text the parsed copied-out files may hold at once, in characters. Past it, the files used least lately
     * are dropped, and parsed again when next needed; without a bound, every library file gone to in a long session
     * would be kept until the build is imported again.
     */
    private static final long MAX_PARSED_CHARS = 32_000_000;

    /**
     * A copied-out file's declarations, with its lines to tell how deep each one is nested.
     */
    private value record Parsed(List<SymbolIndex.Symbol> symbols, List<String> lines) {

        /**
         * How much the file weighs in the cache: its characters.
         */
        int chars() {
            return (int) Math.min(Integer.MAX_VALUE, lines.stream().mapToLong(String::length).sum());
        }
    }

    /**
     * A top-level type in a library: the library, and its file inside the sources jar (or class file inside the jar
     * when {@code source} is false, which opens as an outline). {@code exported} is false for a type in a package its
     * module keeps to itself or to some modules, such as the JDK's {@code jdk.internal.misc}.
     */
    public value record Type(String qualifiedName, Library library, String entry, boolean source, boolean exported) {

        public String simpleName() {
            return qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1);
        }

        public String packageName() {
            return packageOf(qualifiedName);
        }
    }

    private final Path extractRoot;
    private final List<Library> libraries;
    private final Library jdk;
    private final Map<String, Type> byQualifiedName = new HashMap<>();
    private final ListMultimap<String, Type> bySimpleName = ArrayListMultimap.create();
    private final ListMultimap<Library, Type> byLibrary = ArrayListMultimap.create();
    private final Map<Path, Library> extractedFolders = new HashMap<>();
    private final Cache<Path, Parsed> parsed;
    private final Set<Path> outlines = ConcurrentHashMap.newKeySet();

    private LibraryIndex(Path extractRoot, List<Library> libraries, Library jdk, long maxParsedChars) {
        this.extractRoot = extractRoot.toAbsolutePath().normalize();
        this.libraries = List.copyOf(libraries);
        this.jdk = jdk;
        // Evicting on the thread that adds a file keeps it simple: the work is small, and no pool is needed.
        this.parsed = Caffeine.newBuilder()
            .maximumWeight(maxParsedChars)
            .weigher((Path _, Parsed file) -> file.chars())
            .executor(Runnable::run)
            .build();
    }

    public static LibraryIndex empty() {
        return new LibraryIndex(Path.of(""), List.of(), null, MAX_PARSED_CHARS);
    }

    /**
     * An empty index whose parsed files may hold at most {@code maxParsedChars} characters, for tests.
     */
    static LibraryIndex withParsedLimit(long maxParsedChars) {
        return new LibraryIndex(Path.of(""), List.of(), null, maxParsedChars);
    }

    /**
     * How many characters the parsed files held now hold, for tests.
     */
    long parsedChars() {
        parsed.cleanUp();
        return parsed.policy().eviction().orElseThrow().weightedSize().orElseThrow();
    }

    public static LibraryIndex build(List<Library> libraries, Path extractRoot) {
        return build(libraries, null, extractRoot);
    }

    /**
     * Reads the entry lists of the libraries' jars, and of the JDK's sources unless {@code jdk} is null; a jar that
     * cannot be read is left out. {@code extractRoot} is the folder opened files are copied to.
     */
    public static LibraryIndex build(List<Library> libraries, Library jdk, Path extractRoot) {
        var index = new LibraryIndex(extractRoot, libraries, jdk, MAX_PARSED_CHARS);
        var all = new ArrayList<Library>();
        if (jdk != null) {
            all.add(jdk);
        }
        all.addAll(libraries);
        for (var library : all) {
            var types = new ArrayList<Type>();
            var source = library.hasSources() && Files.isRegularFile(library.sources());
            var jar = source ? library.sources() : library.jar();
            try (var zip = new ZipFile(jar.toFile())) {
                var names = new ArrayList<String>();
                var exports = new HashMap<String, Set<String>>();
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var name = entries.nextElement().getName();
                    names.add(name);
                    if (name.endsWith("/module-info.java") && (name.indexOf('/') == name.lastIndexOf('/'))) {
                        // A module's folder, as in the JDK's src.zip: java.base/java/lang/Long.java is java.lang.Long.
                        exports.put(name.substring(0, name.indexOf('/')), exportedPackages(zip, name));
                    }
                }
                for (var name : names) {
                    var slash = name.indexOf('/');
                    var exported = (slash > 0) ? exports.get(name.substring(0, slash)) : null;
                    var path = (exported != null) ? name.substring(slash + 1) : name;
                    var qualified = qualifiedName(path, source);
                    if (qualified != null) {
                        var visible = (exported == null) || exported.contains(packageOf(qualified));
                        types.add(new Type(qualified, library, name, source, visible));
                    }
                }
            } catch (IOException | RuntimeException _) {
                // Missing or broken jar: the library shows without contents.
            }
            types.sort((a, b) -> a.qualifiedName().compareTo(b.qualifiedName()));
            index.byLibrary.putAll(library, types);
            index.extractedFolders.put(index.folderOf(library), library);
            for (var type : types) {
                index.byQualifiedName.putIfAbsent(type.qualifiedName(), type);
                index.bySimpleName.put(type.simpleName(), type);
            }
        }
        return index;
    }

    /**
     * The build's libraries, without the JDK.
     */
    public List<Library> libraries() {
        return libraries;
    }

    /**
     * The JDK whose sources are indexed, or null.
     */
    public Library jdk() {
        return jdk;
    }

    public boolean isEmpty() {
        return libraries.isEmpty() && (jdk == null);
    }

    /**
     * How a library is named to the user: {@code JDK 11.0.17} for the JDK, else its coordinates.
     */
    public String label(Library library) {
        return library.equals(jdk) ? "JDK " + library.version() : library.coordinates();
    }

    /**
     * The type with this fully qualified name, or null.
     */
    public Type type(String qualifiedName) {
        return byQualifiedName.get(qualifiedName);
    }

    /**
     * Every top-level type of every library and of the JDK.
     */
    public List<Type> allTypes() {
        return List.copyOf(byQualifiedName.values());
    }

    /**
     * Where a type is declared: its file copied out of its sources jar (or its outline), at its name. Throws when the
     * file cannot be read.
     */
    public Location location(Type type) throws IOException {
        var path = open(type);
        var pos = symbols(path).stream()
            .filter(symbol -> (symbol.kind() == Declarations.Kind.TYPE) && symbol.name().equals(type.simpleName()))
            .map(symbol -> new Pos(symbol.line(), symbol.column()))
            .findFirst()
            .orElse(new Pos(0, 0));
        return new Location(path, pos);
    }

    public List<Type> typesNamed(String simpleName) {
        return Collections.unmodifiableList(bySimpleName.get(simpleName));
    }

    /**
     * A library's top-level types, sorted by name.
     */
    public List<Type> types(Library library) {
        return Collections.unmodifiableList(byLibrary.get(library));
    }

    /**
     * Tells whether a file was copied out of a library's sources, so it is read-only.
     */
    public boolean isLibraryFile(Path file) {
        return libraryOf(file) != null;
    }

    /**
     * The library a copied-out file came from, or null when it did not come from one.
     */
    public Library libraryOf(Path file) {
        var path = file.toAbsolutePath().normalize();
        if (!path.startsWith(extractRoot)) {
            return null;
        }
        for (var folder = path.getParent(); (folder != null) && folder.startsWith(extractRoot); folder = folder.getParent()) {
            var library = extractedFolders.get(folder);
            if (library != null) {
                return library;
            }
        }
        return null;
    }

    /**
     * Copies a type's source file out of its sources jar, unless that was done before, and returns the copy. For a
     * library without sources, writes the {@link ClassOutline} of its class file instead (named like its source file).
     */
    public Path open(Type type) throws IOException {
        var folder = folderOf(type.library());
        var entry = type.entry();
        if (!type.source()) {
            entry = entry.substring(0, entry.length() - ".class".length()) + ".java";
        }
        var target = folder.resolve(entry).normalize();
        if (!target.startsWith(folder)) {
            throw new IOException("Unsafe entry name in " + type.library().sources() + ": " + type.entry());
        }
        if (!type.source()) {
            return outline(type, target);
        }
        if (Files.isRegularFile(target)) {
            return target;
        }
        try (var zip = new ZipFile(type.library().sources().toFile())) {
            var zipEntry = zip.getEntry(type.entry());
            if (zipEntry == null) {
                throw new IOException(type.entry() + " is no longer in " + type.library().sources());
            }
            try (var in = zip.getInputStream(zipEntry)) {
                writeReadOnly(target, in.readAllBytes());
            }
        }
        return target;
    }

    /**
     * Tells whether a file is the outline of a class from a library without sources, rather than a real source file.
     */
    public boolean isOutline(Path file) {
        var path = file.toAbsolutePath().normalize();
        return outlines.contains(path) || (isLibraryFile(path) && isCurrentOutline(path));
    }

    private Path outline(Type type, Path target) throws IOException {
        if (outlines.contains(target) || isCurrentOutline(target)) {
            outlines.add(target);
            return target;
        }
        var jar = type.library().jar();
        try (var zip = new ZipFile(jar.toFile())) {
            var bytes = read(zip, type.entry());
            if (bytes == null) {
                throw new IOException(type.entry() + " is no longer in " + jar);
            }
            var text = ClassOutline.render(bytes, label(type.library()), internalName -> read(zip, internalName + ".class"));
            writeReadOnly(target, text.getBytes(StandardCharsets.UTF_8));
        }
        parsed.invalidate(target);
        outlines.add(target);
        return target;
    }

    /**
     * The packages a module's module-info.java exports to every module.
     */
    private static Set<String> exportedPackages(ZipFile zip, String moduleInfo) throws IOException {
        return EXPORTS.matcher(new String(read(zip, moduleInfo), StandardCharsets.UTF_8))
            .results()
            .map(match -> match.group(1))
            .collect(Collectors.toSet());
    }

    private static String packageOf(String qualifiedName) {
        var dot = qualifiedName.lastIndexOf('.');
        return (dot < 0) ? "" : qualifiedName.substring(0, dot);
    }

    private static byte[] read(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null) {
            return null;
        }
        try (var in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    /**
     * Whether a file is an outline written in the current format; an outline from an older decaf4j is written again.
     */
    private static boolean isCurrentOutline(Path file) {
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            var first = reader.readLine();
            return (first != null) && first.startsWith(ClassOutline.MARKER);
        } catch (IOException _) {
            return false;
        }
    }

    /**
     * Writes a file whole, read-only, so a reader never sees half of it; a file already there is replaced.
     */
    private static void writeReadOnly(Path target, byte[] content) throws IOException {
        Files.createDirectories(target.getParent());
        var temporary = Files.createTempFile(target.getParent(), ".extract", ".tmp");
        Files.write(temporary, content);
        temporary.toFile().setWritable(false);
        if (Files.exists(target)) {
            target.toFile().setWritable(true);
            Files.delete(target);
        }
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * The declarations in a copied-out file worth jumping to: its types and their members. Read once per file, unless
     * the file was dropped from the cache of parsed files since.
     */
    public List<SymbolIndex.Symbol> symbols(Path file) {
        return parse(file).symbols();
    }

    /**
     * The declarations named {@code name} that belong to a copied-out file's top-level type itself, rather than to a
     * type nested in it: of those with the name, the least indented ones.
     */
    public List<SymbolIndex.Symbol> members(Path file, String name) {
        var parsedFile = parse(file);
        var named = parsedFile.symbols().stream().filter(symbol -> symbol.name().equals(name)).toList();
        var least = named.stream().mapToInt(symbol -> indentation(parsedFile.lines(), symbol.line())).min().orElse(0);
        return named.stream().filter(symbol -> indentation(parsedFile.lines(), symbol.line()) == least).toList();
    }

    private Parsed parse(Path file) {
        return parsed.get(file, path -> {
            try {
                var lines = List.of(Files.readString(path, StandardCharsets.UTF_8).split("\r?\n", -1));
                return new Parsed(SymbolIndex.extract(path, lines, Language.forFile(path)), lines);
            } catch (IOException | RuntimeException _) {
                return new Parsed(List.of(), List.of());
            }
        });
    }

    private static int indentation(List<String> lines, int line) {
        if ((line < 0) || (line >= lines.size())) {
            return 0;
        }
        var text = lines.get(line);
        var column = 0;
        for (var i = 0; (i < text.length()) && Character.isWhitespace(text.charAt(i)); i++) {
            column += (text.charAt(i) == '\t') ? 4 : 1;
        }
        return column;
    }

    private Path folderOf(Library library) {
        var name = library.artifact() + "-" + library.version() + ((library.classifier() == null) ? "" : "-" + library.classifier());
        return extractRoot.resolve(safe(library.group())).resolve(safe(name));
    }

    private static String safe(String part) {
        return part.replaceAll("[^A-Za-z0-9._+-]", "_");
    }

    /**
     * The qualified name of the top-level type an entry holds, or null when it holds none: {@code org/x/Y.java} is
     * {@code org.x.Y}; in a jar, {@code org/x/Y.class} is, but nested classes ({@code Y$Z.class}), package and module
     * descriptors, and anything under META-INF are not.
     */
    static String qualifiedName(String entry, boolean source) {
        if (entry.endsWith("/") || entry.startsWith("META-INF/")) {
            return null;
        }
        var dot = entry.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        var extension = entry.substring(dot);
        var known = source ? SOURCE_EXTENSIONS.contains(extension) : extension.equals(".class");
        var base = entry.substring(0, dot);
        var simple = base.substring(base.lastIndexOf('/') + 1);
        if (!known || simple.contains("$") || simple.contains("-") || simple.equals("package-info") || simple.equals("module-info")) {
            return null;
        }
        return base.replace('/', '.');
    }
}
