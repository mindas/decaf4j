package decaf4j.controllers;

import com.google.common.collect.Multimaps;
import decaf4j.analysis.Completion;
import decaf4j.analysis.Completions;
import decaf4j.analysis.DataFlow;
import decaf4j.analysis.FileAnalysis;
import decaf4j.analysis.FileAnalysis.Implementations;
import decaf4j.analysis.FileAnalysis.Inheritors;
import decaf4j.analysis.ImportNeeds;
import decaf4j.analysis.Inspection;
import decaf4j.analysis.JavaAnalyzer;
import decaf4j.analysis.JavaSetup;
import decaf4j.analysis.Signatures;
import decaf4j.analysis.SourceLookup;
import decaf4j.models.FileSearch;
import decaf4j.models.Library;
import decaf4j.models.Pos;
import decaf4j.models.ProjectSettings;
import decaf4j.models.Work;
import decaf4j.navigation.LibraryIndex;
import decaf4j.navigation.SymbolIndex;
import decaf4j.process.CpuUse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The type-aware Java model: analyses Java files with javac in the background, for their errors and warnings and what
 * each name in them refers to, works out what code completion offers, finds where a declaration is used, and what
 * extends, implements or overrides a file's types and methods. It runs on three virtual threads, each with an analyzer
 * of its own (javac's file manager is not shared between threads): one for the file being edited, its analyses and
 * completions; one for Find Usages, which can take many seconds in a large project and so does not hold up the others;
 * and one for what inherits from a file's declarations, which reads the project's files as Find Usages does. On the
 * first, a completion goes before any analysis waiting, and one running stops for it and runs again afterwards, as the
 * user waits for a completion; on the third, Go to Implementation goes before the inheritors of a file in the same way.
 * A file asked about again before its turn is analysed once, as it is last. Results are reported on those threads.
 */
public final class JavaController {

    /**
     * What an analysis came to, for the version of the file's text it was asked about.
     */
    public sealed interface Result permits Analysed, Failed {

        Path file();

        int version();
    }

    public value record Analysed(Path file, int version, FileAnalysis analysis) implements Result {
    }

    /**
     * javac could not analyse the file, as when the JDK decaf4j runs on has no compiler.
     */
    public value record Failed(Path file, int version, String problem) implements Result {
    }

    /**
     * What code completion offers at {@code caret}, at {@code version} of the file's document; {@code completions} is
     * null when javac could not work it out.
     */
    public value record Completed(Path file, int version, Pos caret, Completions completions) {
    }

    /**
     * What can be asked about the code at the caret.
     */
    public enum Insight {
        PARAMETERS,
        DOCUMENTATION,
        CREATIONS
    }

    /**
     * Something about the code at the caret that the user waits for, worked out by an analyzer with the sources of the
     * libraries at hand.
     */
    public interface InsightWork<T> {
        T run(JavaAnalyzer java, SourceLookup libraries) throws IOException;
    }

    /**
     * Where Find Usages reports to. It is called on the controller's thread.
     */
    public interface UsageResults {

        /**
         * The usages of the declaration {@code description} names, grouped by file and line, found in {@code analysed}
         * of the project's {@code total} Java files (those that have its name in them).
         */
        void found(String description, List<FileSearch.FileHits> files, int analysed, int total);

        void finished(SearchController.Summary summary);

        void failed(String problem);
    }

    /**
     * What a refactoring works out with javac, given the analyzer for its file and the project's Java files; it throws
     * {@link IllegalArgumentException}, saying why, when it cannot be done.
     */
    @FunctionalInterface
    public interface RefactoringWork<T> {

        T run(JavaAnalyzer java, List<Path> javaFiles, BooleanSupplier stopped) throws IOException;
    }

    /**
     * What a refactoring's work came to: what it worked out, which may be null when there was nothing to work on, or why
     * it could not be done.
     */
    public sealed interface Worked<T> {
    }

    public value record Done<T>(T result) implements Worked<T> {
    }

    public value record Refused<T>(String reason) implements Worked<T> {
    }

    /**
     * Where a step of data flow reports to. It is called on the controller's thread.
     */
    public interface DataFlowResults {

        /**
         * The step; null when nothing at the place has a data flow.
         */
        void found(DataFlow flow);

        void failed(String problem);
    }

    /**
     * What a file's imports must supply, at a version of its document; {@code needs} is null when javac could not
     * analyse it, and {@code problem} says why.
     */
    public value record ImportsNeeded(Path file, int version, ImportNeeds needs, String problem) {
    }

    /**
     * What extends, implements or overrides the types and methods of a file, as {@code version} of its text declares
     * them; {@code inheritors} is null when javac could not work it out.
     */
    public value record Hierarchy(Path file, int version, Inheritors inheritors) {
    }

    /**
     * Where Go to Implementation reports to. It is called on the controller's thread.
     */
    public interface ImplementationResults {

        /**
         * What extends or implements the type, or overrides or implements the method, at the position asked about.
         */
        void found(Implementations implementations);

        void failed(String problem);
    }

    /**
     * A file to analyse: its text as the editor has it, at a version of its document.
     */
    private value record Request(Path file, int version, String text, Map<Path, String> unsaved, Consumer<Result> done) {
    }

    private value record CompletionRequest(Path file,
                                           int version,
                                           String text,
                                           Pos caret,
                                           Map<Path, String> unsaved,
                                           Consumer<Completed> done) {
    }

    private value record HierarchyRequest(Path file, int version, String text, Map<Path, String> unsaved, Consumer<Hierarchy> done) {
    }

    private value record ImplementationsRequest(Path file, String text, Pos pos, Map<Path, String> unsaved, ImplementationResults results) {
    }

    /**
     * The most classes not imported that one completion offers.
     */
    private static final int IMPORTABLE_LIMIT = 2000;

    /**
     * Packages whose classes are the JDK's own business, not offered to import from a library's jar either.
     */
    private static final List<String> INTERNAL = List.of("sun.", "com.sun.", "jdk.internal.");

    /**
     * Whom the lanes' work is done for, in the Activity Monitor: the project configured.
     */
    private final CpuUse.Owner cpu = new CpuUse.Owner("");

    /**
     * Analyses and completions, for the file being edited; the CPU of completions and of import lookups counts as code
     * insight, the rest as Java analysis.
     */
    private final Lane editing = new Lane("java-analysis", Work.JAVA_ANALYSIS);

    /**
     * Find Usages.
     */
    private final Lane searching = new Lane("java-usages", Work.CODE_INSIGHT);

    /**
     * What inherits from a file's declarations, and Go to Implementation, whose CPU counts as code insight.
     */
    private final Lane hierarchy = new Lane("java-hierarchy", Work.IMPLEMENTATION_MARKERS);

    /**
     * Brings the project's signatures up to date, so that the other lanes' javac reads its classes from class files.
     */
    private final Lane signing = new Lane("java-signatures", Work.JAVA_SIGNATURES);

    /**
     * Data flow to and from here, a step at a time.
     */
    private final Lane flowing = new Lane("java-dataflow", Work.CODE_INSIGHT);

    /**
     * The refactorings: working out what they change, one after another.
     */
    private final Lane refactoring = new Lane("java-refactoring", Work.CODE_INSIGHT);

    /**
     * The work the user may be waiting on: analysing the file in the editor, finding what implements its declarations,
     * Find Usages, Go to Implementation and preparing the project's signatures. Completions are not reported, as they
     * run all the time while the user types.
     */
    private final Activities activities = new Activities();

    /**
     * Whether bringing the signatures up to date is asked for and not yet started, so that changes coming together
     * start it once.
     */
    private final AtomicBoolean syncAsked = new AtomicBoolean();

    /**
     * Turns true when the controller closes, which stops bringing the signatures up to date.
     */
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * The latest request for each file not yet taken by the editing thread.
     */
    private final Map<Path, Request> pending = new ConcurrentHashMap<>();

    /**
     * The latest completion asked for and not yet taken by the editing thread: only the latest is worked out.
     */
    private final AtomicReference<CompletionRequest> pendingCompletion = new AtomicReference<>();

    /**
     * What is asked about the code at the caret and not yet taken by the editing thread, at most one of a kind.
     */
    private final Map<Insight, Runnable> pendingInsight = Collections.synchronizedMap(new EnumMap<>(Insight.class));

    /**
     * The latest request for each file's inheritors not yet taken by the hierarchy thread.
     */
    private final Map<Path, HierarchyRequest> pendingHierarchy = new ConcurrentHashMap<>();

    /**
     * The latest Go to Implementation asked for and not yet taken by the hierarchy thread.
     */
    private final AtomicReference<ImplementationsRequest> pendingImplementations = new AtomicReference<>();

    private final SymbolIndex index;
    private final Supplier<LibraryIndex> libraries;

    /**
     * Where the signatures of each setup are kept; null to keep none, so that javac reads the project's classes from
     * their sources.
     */
    private final Path signaturesRoot;

    /**
     * The project's setup; read on both threads.
     */
    private volatile JavaSetup setup = new JavaSetup(List.of(), List.of(), Runtime.version().feature(), false);

    /**
     * The setup without signatures, once configured; null before.
     */
    private volatile JavaSetup plain;

    /**
     * Whether the project's signatures are kept and read (Java signatures, a kind of background work).
     */
    private volatile boolean signaturesOn = true;

    /**
     * The inspections the project has on; read on both threads.
     */
    private volatile Set<Inspection> inspections = Inspection.defaults();

    /**
     * The Find Usages running, stopped by the next one or the Stop button.
     */
    private volatile AtomicBoolean usagesStopped = new AtomicBoolean();

    /**
     * The steps of the data flow tree shown, stopped when another is asked for.
     */
    private volatile AtomicBoolean flowStopped = new AtomicBoolean();

    /**
     * A controller that offers, besides what javac finds, the classes of {@code index} (the project's) and of
     * {@code libraries} (the libraries' and the JDK's) to import.
     */
    public JavaController(SymbolIndex index, Supplier<LibraryIndex> libraries) {
        this(index, libraries, null);
    }

    /**
     * A controller as {@link #JavaController(SymbolIndex, Supplier)} makes, that keeps the signatures of the project's
     * classes under {@code signaturesRoot} ({@link Signatures}), and brings them up to date in the background after
     * each {@link #configure} and {@link #sourcesChanged}.
     */
    public JavaController(SymbolIndex index, Supplier<LibraryIndex> libraries, Path signaturesRoot) {
        this.index = index;
        this.libraries = libraries;
        this.signaturesRoot = signaturesRoot;
    }

    /**
     * Sets up the project's Java: the source roots found under {@code project} (in the background), the jars of its
     * libraries, and the release its language level says, or its JDK's when it sets none. Later requests use it. The
     * signatures for the setup are then brought up to date, when the controller keeps them.
     */
    public void configure(Path project, List<Library> libraries, ProjectSettings settings) {
        var classpath = new ArrayList<Path>();
        for (var library : libraries) {
            if ((library.jar() != null) && !classpath.contains(library.jar())) {
                classpath.add(library.jar());
            }
        }
        inspections = Inspection.enabled(settings.inspections());
        var level = settings.languageLevel();
        var release = JavaSetup.release(level.release(), settings.jdkVersion());
        var preview = level.preview() && (release == Runtime.version().feature());
        if (project != null) {
            cpu.rename(String.valueOf(project.getFileName()));
        }
        editing.submit(() -> {
            List<Path> roots;
            try {
                roots = (project == null) ? List.of() : JavaSetup.sourceRoots(project, () -> false);
            } catch (IOException _) {
                roots = List.of();
            }
            plain = new JavaSetup(roots, classpath, release, preview);
            setup = withSignatures(plain);
            sourcesChanged();
        });
    }

    /**
     * Keeps and reads the project's signatures, or stops doing so; off, javac reads the project's sources.
     */
    public void useSignatures(boolean on) {
        if (signaturesOn == on) {
            return;
        }
        signaturesOn = on;
        editing.submit(() -> {
            var current = plain;
            if (current != null) {
                setup = withSignatures(current);
                sourcesChanged();
            }
        });
    }

    private JavaSetup withSignatures(JavaSetup current) {
        if ((signaturesRoot == null) || !signaturesOn) {
            return current;
        }
        return current.withSignatures(Signatures.folder(signaturesRoot, current));
    }

    /**
     * Brings the signatures of the project's classes up to date in the background, after its Java files changed on
     * disk. Until then, javac reads a file changed since its signatures were written from its source.
     */
    public void sourcesChanged() {
        if ((signaturesRoot != null) && signaturesOn && !syncAsked.getAndSet(true)) {
            signing.submit(this::syncSignatures);
        }
    }

    public JavaSetup setup() {
        return setup;
    }

    /**
     * The inspections the project has on, which each analysis looks for.
     */
    public Set<Inspection> inspections() {
        return inspections;
    }

    /**
     * Has later analyses look for the inspections a project's settings choose, by their ids, without setting up its
     * Java again.
     */
    public void useInspections(Map<String, Boolean> chosen) {
        inspections = Inspection.enabled(chosen);
    }

    /**
     * Analyses a file whose text is {@code text}, at {@code version} of its document, with the other files open in the
     * editor as {@code unsaved} has them; {@code done} gets the result.
     */
    public void analyze(Path file, int version, String text, Map<Path, String> unsaved, Consumer<Result> done) {
        var key = file.toAbsolutePath().normalize();
        var waiting = pending.put(key, new Request(key, version, text, Map.copyOf(unsaved), done));
        if (waiting == null) {
            editing.submit(() -> analyzeNext(key));
        }
    }

    /**
     * Analyses the text waiting for a file, after any completion asked for. A completion asked for while javac is at it
     * stops it; the file is analysed again after the completion, unless a newer text of it is waiting by then.
     */
    private void analyzeNext(Path key) {
        completePending();
        var request = pending.remove(key);
        if (request == null) {
            return;
        }
        try (var _ = activities.start("Analysing " + request.file().getFileName())) {
            var java = editing.analyzerFor(request.file(), request.text());
            BooleanSupplier cancelled = () -> (pendingCompletion.get() != null) || !pendingInsight.isEmpty();
            var analysis = java.analyze(request.file(), request.text(), request.unsaved(), cancelled, inspections);
            request.done().accept(new Analysed(request.file(), request.version(), analysis));
        } catch (CancellationException _) {
            if (pending.putIfAbsent(key, request) == null) {
                editing.submit(() -> analyzeNext(key));
            }
        } catch (IOException | RuntimeException e) {
            var problem = "javac cannot analyse " + request.file().getFileName() + ": " + e;
            request.done().accept(new Failed(request.file(), request.version(), problem));
        }
    }

    /**
     * Works out what code completion offers at {@code caret} in a file whose text is {@code text}, at {@code version} of
     * its document, with the other files open in the editor as {@code unsaved} has them; {@code done} gets it. A newer
     * request replaces one not yet started. It goes before the analyses waiting, and stops one that is running. Where a
     * class can go and the name typed starts with a capital, the project's and the libraries' classes that match it and
     * are not imported are offered too, with their import.
     */
    public void complete(Path file, int version, String text, Pos caret, Map<Path, String> unsaved, Consumer<Completed> done) {
        var key = file.toAbsolutePath().normalize();
        var request = new CompletionRequest(key, version, text, caret, Map.copyOf(unsaved), done);
        if (pendingCompletion.getAndSet(request) == null) {
            editing.submit(this::completePending);
        }
    }

    /**
     * Works out the completion asked for last, if it has not been yet.
     */
    private void completePending() {
        CpuUse.as(editing.use(Work.CODE_INSIGHT), this::completeWaiting);
        CpuUse.as(editing.use(Work.CODE_INSIGHT), this::insightWaiting);
    }

    /**
     * Works out something about the code at the caret of a file whose text is {@code text}, as {@link #complete} does
     * completions: before the analyses waiting, stopping one that is running, and in place of an earlier request of its
     * kind not yet started. {@code done} gets what {@code work} gives, or null when it fails.
     */
    public <T> void insight(Insight kind, Path file, String text, InsightWork<T> work, Consumer<T> done) {
        var key = file.toAbsolutePath().normalize();
        pendingInsight.put(kind, () -> {
            T result = null;
            try {
                result = work.run(editing.analyzerFor(key, text), this::librarySource);
            } catch (IOException | RuntimeException _) {
                // Code javac cannot make sense of has nothing to show.
            }
            done.accept(result);
        });
        editing.submit(this::completePending);
    }

    private void insightWaiting() {
        for (var kind : Insight.values()) {
            var request = pendingInsight.remove(kind);
            if (request != null) {
                request.run();
            }
        }
    }

    /**
     * The sources of the libraries' and the JDK's classes, for the parameters' names their class files lack.
     */
    public SourceLookup librarySources() {
        return this::librarySource;
    }

    /**
     * The source of a library's or the JDK's class, or null when it has none.
     */
    private String librarySource(String qualifiedName) {
        var index = libraries.get();
        var type = index.type(qualifiedName);
        if ((type == null) || !type.source()) {
            return null;
        }
        try {
            return Files.readString(index.open(type));
        } catch (IOException _) {
            return null;
        }
    }

    private void completeWaiting() {
        var taken = pendingCompletion.getAndSet(null);
        if (taken != null) {
            taken.done().accept(completeNow(taken));
        }
    }

    private Completed completeNow(CompletionRequest request) {
        try {
            var java = editing.analyzerFor(request.file(), request.text());
            var completions = java.complete(request.file(), request.text(), request.caret(), request.unsaved());
            var line = request.text().lines().skip(completions.start().line()).findFirst().orElse("");
            var from = Math.min(completions.start().column(), line.length());
            var typed = line.substring(from, Math.clamp(request.caret().column(), from, line.length()));
            var place = completions.place();
            var classPlace = (place == Completions.Place.CODE) || (place == Completions.Place.TYPE) || (place == Completions.Place.NEW);
            if (classPlace && !typed.isEmpty() && Character.isUpperCase(typed.charAt(0))) {
                completions = withImportable(completions, typed, request.file(), java.exportedPackages());
            }
            return new Completed(request.file(), request.version(), request.caret(), completions);
        } catch (IOException | RuntimeException _) {
            return new Completed(request.file(), request.version(), request.caret(), null);
        }
    }

    /**
     * Adds the classes that match {@code typed}, are not in scope already, and so would be imported: the project's
     * top-level Java classes, and the libraries' classes and those of the packages the JDK exports.
     */
    private Completions withImportable(Completions completions, String typed, Path file, Set<String> exported) {
        var inScope = new HashSet<String>();
        for (var item : completions.items()) {
            if (item.kind() == Completion.Kind.TYPE) {
                inScope.add(item.name());
            }
        }
        var creating = completions.place() == Completions.Place.NEW;
        var offered = new LinkedHashMap<String, Completion>();
        for (var symbol : index.classes()) {
            if (!symbol.topLevel() || !JavaSetup.isJava(symbol.file()) || symbol.file().equals(file)) {
                continue;
            }
            var pack = packageOf(symbol.file());
            if ((pack != null) && !pack.isEmpty()) {
                importable(offered, inScope, symbol.name(), pack, typed, creating);
            }
        }
        var libraryIndex = libraries.get();
        for (var type : libraryIndex.allTypes()) {
            if (offered.size() >= IMPORTABLE_LIMIT) {
                break;
            }
            var pack = type.packageName();
            var fromJdk = type.library().equals(libraryIndex.jdk());
            var usable = fromJdk ? (exported.isEmpty() || exported.contains(pack)) : INTERNAL.stream().noneMatch(pack::startsWith);
            if (!pack.isEmpty() && usable && !pack.equals("java.lang")) {
                importable(offered, inScope, type.simpleName(), pack, typed, creating);
            }
        }
        var items = new ArrayList<>(completions.items());
        items.addAll(offered.values());
        return new Completions(completions.start(), completions.place(), items, completions.importSpot());
    }

    /**
     * Finds the classes called {@code name} that a file whose text is {@code text} could import, to put right a name
     * javac could not resolve: the project's top-level Java classes, then the libraries' classes and those of the
     * packages the JDK exports, the JDK's first; {@code done} gets their qualified names, on the analysis thread.
     */
    public void importCandidates(Path file, String text, String name, Consumer<List<String>> done) {
        var key = file.toAbsolutePath().normalize();
        editing.submit(Work.CODE_INSIGHT, () -> {
            Set<String> exported;
            try {
                exported = editing.analyzerFor(key, text).exportedPackages();
            } catch (IOException | RuntimeException _) {
                exported = Set.of();
            }
            var fromProject = new TreeSet<String>();
            for (var symbol : index.classes()) {
                if (symbol.topLevel() && JavaSetup.isJava(symbol.file()) && !symbol.file().equals(key) && symbol.name().equals(name)) {
                    var pack = packageOf(symbol.file());
                    if ((pack != null) && !pack.isEmpty()) {
                        fromProject.add(pack + "." + name);
                    }
                }
            }
            Comparator<String> jdkFirst = Comparator.comparing(each -> !each.startsWith("java."));
            var fromLibraries = new TreeSet<String>(jdkFirst.thenComparing(Comparator.naturalOrder()));
            var libraryIndex = libraries.get();
            for (var type : libraryIndex.allTypes()) {
                var pack = type.packageName();
                if (!type.simpleName().equals(name) || pack.isEmpty() || pack.equals("java.lang")) {
                    continue;
                }
                var fromJdk = type.library().equals(libraryIndex.jdk());
                var usable = fromJdk ? (exported.isEmpty() || exported.contains(pack)) : INTERNAL.stream().noneMatch(pack::startsWith);
                if (usable) {
                    fromLibraries.add(pack + "." + name);
                }
            }
            var found = new ArrayList<String>(fromProject);
            for (var each : fromLibraries) {
                if (!found.contains(each)) {
                    found.add(each);
                }
            }
            done.accept(found);
        });
    }

    private static void importable(Map<String, Completion> offered,
                                   Set<String> inScope,
                                   String name,
                                   String pack,
                                   String typed,
                                   boolean creating) {
        if ((offered.size() >= IMPORTABLE_LIMIT) || inScope.contains(name) || (Completion.match(name, typed) < 0)) {
            return;
        }
        var qualified = pack + "." + name;
        var insert = creating ? name + "()" : name;
        var caret = creating ? name.length() + 1 : name.length();
        offered.putIfAbsent(qualified, new Completion(name, name, pack, Completion.Kind.TYPE, insert, caret, 4, qualified, qualified));
    }

    /**
     * The package of a project's Java file, from its folders under the source root it is in; null when it is under none.
     */
    private String packageOf(Path file) {
        for (var root : setup.sourceRoots()) {
            if (file.startsWith(root)) {
                var folder = root.relativize(file).getParent();
                return (folder == null) ? "" : folder.toString().replace(file.getFileSystem().getSeparator(), ".");
            }
        }
        return null;
    }

    /**
     * Finds the usages of what is named at {@code pos} in a file, among the Java files under the project's source roots,
     * stopping the last Find Usages if it still runs. It runs on a thread of its own, so the file being edited is still
     * analysed meanwhile.
     */
    public void usages(Path file, String text, Pos pos, Map<Path, String> unsaved, UsageResults results) {
        stopUsages();
        var stopped = new AtomicBoolean();
        usagesStopped = stopped;
        var key = file.toAbsolutePath().normalize();
        var open = Map.copyOf(unsaved);
        searching.submit(activities.during("Finding usages", () -> findUsages(key, text, pos, open, results, stopped)));
    }

    /**
     * Finds what extends, implements or overrides the types and methods a file whose text is {@code text} declares, at
     * {@code version} of its document, among the Java files under the project's source roots, with the other files open
     * in the editor as {@code unsaved} has them; {@code done} gets it. A newer request for the file replaces one not yet
     * started, and stops one running.
     */
    public void inheritors(Path file, int version, String text, Map<Path, String> unsaved, Consumer<Hierarchy> done) {
        var key = file.toAbsolutePath().normalize();
        var waiting = pendingHierarchy.put(key, new HierarchyRequest(key, version, text, Map.copyOf(unsaved), done));
        if (waiting == null) {
            hierarchy.submit(() -> inheritorsNext(key));
        }
    }

    /**
     * Finds the inheritors waiting for a file, after any Go to Implementation asked for, which stops it as a completion
     * stops an analysis.
     */
    private void inheritorsNext(Path key) {
        implementationsPending();
        var request = pendingHierarchy.remove(key);
        if (request == null) {
            return;
        }
        try (var _ = activities.start("Finding implementations for " + request.file().getFileName())) {
            var java = hierarchy.analyzerFor(request.file(), request.text());
            var files = JavaSetup.javaFiles(setup.sourceRoots(), () -> false);
            var found = java.inheritors(
                request.file(),
                request.text(),
                request.unsaved(),
                files,
                () -> (pendingImplementations.get() != null) || pendingHierarchy.containsKey(key)
            );
            request.done().accept(new Hierarchy(request.file(), request.version(), found));
        } catch (CancellationException _) {
            if (pendingHierarchy.putIfAbsent(key, request) == null) {
                hierarchy.submit(() -> inheritorsNext(key));
            }
        } catch (IOException | RuntimeException _) {
            request.done().accept(new Hierarchy(request.file(), request.version(), null));
        }
    }

    /**
     * Finds what extends or implements the type named at {@code pos} in a file, or overrides or implements the method
     * named there, among the Java files under the project's source roots. A newer request replaces one not yet started.
     */
    public void implementations(Path file, String text, Pos pos, Map<Path, String> unsaved, ImplementationResults results) {
        var key = file.toAbsolutePath().normalize();
        var request = new ImplementationsRequest(key, text, pos, Map.copyOf(unsaved), results);
        if (pendingImplementations.getAndSet(request) == null) {
            hierarchy.submit(this::implementationsPending);
        }
    }

    private void implementationsPending() {
        CpuUse.as(hierarchy.use(Work.CODE_INSIGHT), this::findImplementationsWaiting);
    }

    private void findImplementationsWaiting() {
        var request = pendingImplementations.getAndSet(null);
        if (request == null) {
            return;
        }
        try (var _ = activities.start("Finding implementations")) {
            var java = hierarchy.analyzerFor(request.file(), request.text());
            var files = JavaSetup.javaFiles(setup.sourceRoots(), () -> false);
            var found = java.implementations(request.file(), request.text(), request.pos(), request.unsaved(), files, () -> false);
            if (found == null) {
                request.results().failed("Go to Implementation: the caret is not on a type or method");
            } else {
                request.results().found(found);
            }
        } catch (IOException | RuntimeException e) {
            request.results().failed("Go to Implementation failed: " + e);
        }
    }

    /**
     * The work running in the background that the user may be waiting on.
     */
    public Activities activities() {
        return activities;
    }

    /**
     * Works out a refactoring of a file whose text is {@code text}, with the files open in the editor as they are, on a
     * thread of its own, reporting {@code activity} meanwhile; {@code done} gets what it came to, on that thread.
     */
    public <T> void refactor(Path file, String text, String activity, RefactoringWork<T> work, Consumer<Worked<T>> done) {
        var key = file.toAbsolutePath().normalize();
        refactoring.submit(activities.during(activity, () -> {
            Worked<T> worked;
            try {
                var java = refactoring.analyzerFor(key, text);
                var files = JavaSetup.javaFiles(setup.sourceRoots(), closed::get);
                worked = new Done<>(work.run(java, files, closed::get));
            } catch (IllegalArgumentException e) {
                worked = new Refused<>(e.getMessage());
            } catch (CancellationException _) {
                return;
            } catch (IOException | RuntimeException e) {
                worked = new Refused<>(activity + " failed: " + e);
            }
            done.accept(worked);
        }));
    }

    /**
     * Works out one step of data flow from what is between {@code start} and {@code end} in a file (see
     * {@link JavaAnalyzer#dataFlow}), with the files open in the editor as {@code unsaved} has them. Steps run one after
     * another; {@code fresh} starts a new tree, and the steps of the last one that have not finished are dropped.
     */
    public void dataFlow(Path file,
                         String text,
                         Pos start,
                         Pos end,
                         DataFlow.Direction direction,
                         Map<Path, String> unsaved,
                         boolean fresh,
                         DataFlowResults results) {
        if (fresh) {
            flowStopped.set(true);
            flowStopped = new AtomicBoolean();
        }
        var stopped = flowStopped;
        var key = file.toAbsolutePath().normalize();
        var open = Map.copyOf(unsaved);
        flowing.submit(activities.during("Analysing data flow", () -> {
            if (stopped.get()) {
                return;
            }
            try {
                var java = flowing.analyzerFor(key, text);
                var files = JavaSetup.javaFiles(setup.sourceRoots(), stopped::get);
                var flow = java.dataFlow(key, text, start, end, direction, open, files, stopped::get);
                if (!stopped.get()) {
                    results.found(flow);
                }
            } catch (CancellationException _) {
                // A newer tree was asked for.
            } catch (IOException | RuntimeException e) {
                results.failed("Data flow failed: " + e);
            }
        }));
    }

    /**
     * Works out what the imports of a file whose text is {@code text}, at {@code version} of its document, must supply,
     * with the other files open in the editor as {@code unsaved} has them, for Optimize Imports; {@code done} gets it.
     */
    public void importNeeds(Path file, int version, String text, Map<Path, String> unsaved, Consumer<ImportsNeeded> done) {
        var key = file.toAbsolutePath().normalize();
        var open = Map.copyOf(unsaved);
        editing.submit(Work.CODE_INSIGHT, activities.during("Resolving the imports of " + key.getFileName(), () -> {
            try {
                var java = editing.analyzerFor(key, text);
                done.accept(new ImportsNeeded(key, version, java.importNeeds(key, text, open, () -> false), null));
            } catch (IOException | RuntimeException e) {
                done.accept(new ImportsNeeded(key, version, null, "javac cannot analyse " + key.getFileName() + ": " + e));
            }
        }));
    }

    /**
     * Stops the Find Usages running, if any; it reports that it was stopped.
     */
    public void stopUsages() {
        usagesStopped.set(true);
    }

    /**
     * Stops the threads and closes javac's files.
     */
    public void close() {
        closed.set(true);
        stopUsages();
        flowStopped.set(true);
        pending.clear();
        pendingCompletion.set(null);
        pendingHierarchy.clear();
        pendingImplementations.set(null);
        editing.close();
        searching.close();
        hierarchy.close();
        signing.close();
        flowing.close();
        refactoring.close();
    }

    /**
     * Writes the signatures of the files new or changed since they were last written, stopping when the setup changes
     * (a sync for the new one is asked for then) or the controller closes. The analyzer is let go afterwards, as it is
     * needed only now and then.
     */
    private void syncSignatures() {
        syncAsked.set(false);
        var wanted = setup;
        if ((wanted.signatures() == null) || wanted.sourceRoots().isEmpty()) {
            return;
        }
        BooleanSupplier stopped = () -> closed.get() || !setup.equals(wanted);
        try (var _ = activities.start("Preparing Java signatures")) {
            var files = JavaSetup.javaFiles(wanted.sourceRoots(), stopped);
            new Signatures(wanted.signatures()).sync(signing.analyzerFor(wanted), files, stopped, _ -> { });
        } catch (CancellationException _) {
            // Stopped: the setup changed or the controller closed.
        } catch (IOException | RuntimeException _) {
            // javac reads the files without signatures from their sources.
        } finally {
            signing.closeAnalyzer();
        }
    }

    private void findUsages(Path file, String text, Pos pos, Map<Path, String> unsaved, UsageResults results, AtomicBoolean stopped) {
        var started = System.nanoTime();
        try {
            var java = searching.analyzerFor(file, text);
            // The project's files only: a file opened from elsewhere adds its folder to javac's, not to the search.
            var files = JavaSetup.javaFiles(setup.sourceRoots(), stopped::get);
            var usages = java.usages(file, text, pos, unsaved, files, stopped::get);
            if (usages == null) {
                results.failed("Find Usages: the caret is not on a name javac can resolve");
                return;
            }
            var found = hits(usages);
            results.found(usages.description(), found, usages.filesAnalyzed(), files.size());
            var millis = (System.nanoTime() - started) / 1_000_000;
            var summary = new SearchController.Summary(
                usages.usages().size(),
                found.size(),
                usages.filesAnalyzed(),
                files.size(),
                false,
                false,
                millis
            );
            results.finished(summary);
        } catch (CancellationException _) {
            var millis = (System.nanoTime() - started) / 1_000_000;
            results.finished(new SearchController.Summary(0, 0, 0, 0, true, false, millis));
        } catch (IOException | RuntimeException e) {
            results.failed("Find Usages failed: " + e);
        }
    }

    /**
     * Usages as Find in Files shows matches: by file, then by line, in order.
     */
    static List<FileSearch.FileHits> hits(FileAnalysis.Usages usages) {
        var byFile = Multimaps.index(usages.usages(), FileAnalysis.Usage::file);
        var files = new ArrayList<FileSearch.FileHits>();
        for (var file : byFile.keySet()) {
            var byLine = Multimaps.index(byFile.get(file), usage -> usage.start().line());
            var lines = new ArrayList<FileSearch.LineHits>();
            for (var line : byLine.keySet()) {
                var onLine = byLine.get(line);
                var hits = onLine.stream().map(usage -> new FileSearch.Hit(usage.start(), usage.end())).toList();
                lines.add(new FileSearch.LineHits(line, onLine.getFirst().line(), hits));
            }
            files.add(new FileSearch.FileHits(file, lines));
        }
        return files;
    }

    /**
     * A thread that runs javac tasks one after another, with an analyzer of its own. It is a platform thread, so the
     * Activity Monitor can count its CPU, which the JVM cannot measure for a virtual thread.
     *
     * <p>Identity class: it is the thread, and keeps the analyzer it made for the setup in use.
     */
    private final class Lane {

        private final ExecutorService thread;

        /**
         * The analyzer and the setup it was made for; touched only on the thread.
         */
        private JavaAnalyzer analyzer;

        Lane(String name, Work work) {
            thread = Executors.newSingleThreadExecutor(CpuUse.threads(name, use(work)));
        }

        /**
         * Work of a kind done for the project, as the Activity Monitor counts it.
         */
        CpuUse.Use use(Work work) {
            return new CpuUse.Use(work.key(), cpu);
        }

        void submit(Runnable task) {
            try {
                thread.execute(task);
            } catch (RejectedExecutionException _) {
                // Closed: the window is going away.
            }
        }

        /**
         * Runs a task whose CPU counts as {@code work} rather than as the lane's own.
         */
        void submit(Work work, Runnable task) {
            submit(() -> CpuUse.as(use(work), task));
        }

        /**
         * The analyzer for a file: the project's, with the file's own source root added when it is not under one of
         * the project's (a file opened from elsewhere). A new one is made when the setup changed.
         */
        JavaAnalyzer analyzerFor(Path file, String text) throws IOException {
            var wanted = setup;
            var root = JavaSetup.sourceRoot(file, text);
            if (!wanted.sourceRoots().contains(root)) {
                wanted = wanted.withRoot(root);
            }
            return analyzerFor(wanted);
        }

        /**
         * The analyzer for a setup, made again when the setup is another.
         */
        JavaAnalyzer analyzerFor(JavaSetup wanted) throws IOException {
            if ((analyzer == null) || !analyzer.setup().equals(wanted)) {
                closeAnalyzer();
                analyzer = new JavaAnalyzer(wanted);
            }
            return analyzer;
        }

        /**
         * Closes the analyzer and stops the thread, after the tasks already given it.
         */
        void close() {
            submit(() -> {
                closeAnalyzer();
                thread.shutdown();
            });
        }

        private void closeAnalyzer() {
            if (analyzer == null) {
                return;
            }
            try {
                analyzer.close();
            } catch (IOException _) {
                // Its files were only read.
            }
            analyzer = null;
        }
    }
}
