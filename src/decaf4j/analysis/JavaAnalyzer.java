package decaf4j.analysis;

import com.google.common.collect.ListMultimap;
import com.google.common.collect.MultimapBuilder;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.DocTrees;
import com.sun.source.util.JavacTask;
import com.sun.source.util.DocTrees;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TaskEvent;
import com.sun.source.util.TaskListener;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import decaf4j.analysis.FileAnalysis.Implementations;
import decaf4j.analysis.FileAnalysis.Inheritors;
import decaf4j.analysis.FileAnalysis.Member;
import decaf4j.analysis.FileAnalysis.Problem;
import decaf4j.analysis.FileAnalysis.Reference;
import decaf4j.analysis.FileAnalysis.Usage;
import decaf4j.analysis.FileAnalysis.Usages;
import decaf4j.models.Document;
import decaf4j.models.Pos;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/**
 * Java analysed by the JDK's own compiler, through javac's API: a file's errors and warnings as it is typed, what each
 * name in it refers to, resolved by types (so an overloaded method, a field and a local of the same name, or two classes'
 * methods of the same name are told apart), and where a declaration is used in the project. Files open in the editor
 * are read as they are there, saved or not. Other classes are read from the source roots and the classpath only as far
 * as the file needs them, so a file is analysed in a fraction of a second.
 *
 * <p>The file manager is kept from one analysis to the next, so the classpath's jars are opened once. Not thread-safe:
 * analyses run one at a time, on one thread. Identity class: it holds the open file manager.
 */
public final class JavaAnalyzer implements AutoCloseable {

    /**
     * Declarations in order of file, then position.
     */
    private static final Comparator<Declaration.InSource> IN_ORDER = Comparator.comparing((Declaration.InSource at) -> at.file().toString())
        .thenComparing(Declaration.InSource::pos, Comparator.comparingInt(Pos::line).thenComparingInt(Pos::column));

    /**
     * The release sources are parsed at to read their documentation: this JDK's, which takes all that older ones do.
     */
    private static final String NEWEST = Integer.toString(Runtime.version().feature());

    /**
     * javac's code for a class that lacks methods it must implement.
     */
    public static final String UNIMPLEMENTED = "compiler.err.does.not.override.abstract";

    private final JavaSetup setup;
    private final JavaCompiler compiler;
    private final StandardJavaFileManager standard;

    /**
     * The project's signatures, read from class files in place of their sources; null without.
     */
    private final Signatures signatures;

    /**
     * The packages the JDK's modules export to everyone, for the release; worked out when first asked for.
     */
    private Set<String> exportedPackages;

    public JavaAnalyzer(JavaSetup setup) throws IOException {
        this.setup = setup;
        compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IOException("this JDK has no Java compiler (the jdk.compiler module)");
        }
        standard = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8);
        standard.setLocationFromPaths(StandardLocation.SOURCE_PATH, existing(setup.sourceRoots()));
        var classpath = new ArrayList<>(existing(setup.classpath()));
        if (setup.signatures() != null) {
            signatures = new Signatures(setup.signatures());
            classpath.add(Files.createDirectories(signatures.classes()));
        } else {
            signatures = null;
        }
        standard.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath);
    }

    public JavaSetup setup() {
        return setup;
    }

    /**
     * Analyses a file whose text is {@code text}, with the other files open in the editor as {@code unsaved} has them.
     */
    public FileAnalysis analyze(Path file, String text, Map<Path, String> unsaved) throws IOException {
        return analyze(file, text, unsaved, () -> false);
    }

    /**
     * Analyses a file as {@link #analyze(Path, String, Map)} does, but throws {@link CancellationException} when
     * {@code cancelled} turns true first.
     */
    public FileAnalysis analyze(Path file, String text, Map<Path, String> unsaved, BooleanSupplier cancelled) throws IOException {
        return analyze(file, text, unsaved, cancelled, Inspection.defaults());
    }

    /**
     * Analyses a file as {@link #analyze(Path, String, Map, BooleanSupplier)} does, looking for what the
     * {@code inspections} turned on find: javac's lint warnings among them, and decaf4j's own inspections, with their
     * fixes.
     */
    public FileAnalysis analyze(Path file,
                                String text,
                                Map<Path, String> unsaved,
                                BooleanSupplier cancelled,
                                Set<Inspection> inspections) throws IOException {
        var sources = sources(unsaved);
        var target = source(sources, file, text);
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var task = task(sources, diagnostics, List.of(target), List.of(Inspection.lintOption(inspections)));
        var unit = parseAndAnalyze(task, cancelled).getFirst();
        var context = new Context(task);
        var problems = new ArrayList<Problem>();
        var lines = context.lines(unit);
        for (var diagnostic : diagnostics.getDiagnostics()) {
            var error = diagnostic.getKind() == Diagnostic.Kind.ERROR;
            var warning = (diagnostic.getKind() == Diagnostic.Kind.WARNING) || (diagnostic.getKind() == Diagnostic.Kind.MANDATORY_WARNING);
            if ((diagnostic.getSource() != target) || (!error && !warning)) {
                continue;
            }
            var start = diagnostic.getStartPosition();
            if (start == Diagnostic.NOPOS) {
                start = Math.max(0, diagnostic.getPosition());
            }
            var end = diagnostic.getEndPosition();
            if ((end == Diagnostic.NOPOS) || (end < start)) {
                end = start;
            }
            start = nameAfterDot(text, start, diagnostic.getPosition(), end);
            if (UNIMPLEMENTED.equals(diagnostic.getCode())) {
                if (text.charAt((int) start) == '{') {
                    start = creationStart(text, (int) start);
                }
                end = headerEnd(text, start, end);
            }
            var inspection = error ? null : Inspection.ofWarning(diagnostic.getCode());
            if ((inspection != null) && !inspections.contains(inspection)) {
                continue;
            }
            var message = diagnostic.getMessage(null);
            problems.add(new Problem(lines.pos(start), lines.pos(end), error, message, diagnostic.getCode(), inspection, List.of()));
        }
        problems = new ArrayList<>(Inspector.inspect(task, context, unit, setup.release(), inspections, problems));
        var references = new ArrayList<Reference>();
        for (var use : context.names(unit)) {
            var declaration = context.declaration(use.preferred(context.elements));
            if (declaration != null) {
                var flows = flows(use.element());
                var to = flows && (declaration instanceof Declaration.InSource) && (use.element().getKind() != ElementKind.ENUM_CONSTANT);
                var start = lines.pos(use.start());
                references.add(new Reference(start, lines.pos(use.end()), declaration, use.declaring(), to, flows));
            }
        }
        return new FileAnalysis(problems, references, context.members(unit), RunPoints.of(context, unit));
    }

    /**
     * Where the {@code new} that makes an anonymous class starts, from the brace of its body, where javac says the class is.
     */
    private static int creationStart(String text, int brace) {
        var at = brace - 1;
        while ((at > 0) && Character.isWhitespace(text.charAt(at))) {
            at--;
        }
        var depth = 0;
        for (; at > 0; at--) {
            var c = text.charAt(at);
            if (c == ')') {
                depth++;
            } else if ((c == '(') && (--depth == 0)) {
                break;
            }
        }
        var start = text.lastIndexOf("new", at);
        return (start < 0) ? brace : start;
    }

    /**
     * Where a class's declaration ends, before its brace: javac gives a class that lacks methods as a whole, body and
     * all.
     */
    private static long headerEnd(String text, long start, long end) {
        var brace = text.indexOf('{', (int) start);
        var stop = ((brace > start) && (brace < end)) ? brace : end;
        while ((stop > start + 1) && Character.isWhitespace(text.charAt((int) stop - 1))) {
            stop--;
        }
        return stop;
    }

    /**
     * Whether a value flows through what a name refers to: a variable of any kind, or a method (not a constructor).
     */
    private static boolean flows(Element element) {
        return switch (element.getKind()) {
            case FIELD, ENUM_CONSTANT, LOCAL_VARIABLE, PARAMETER, EXCEPTION_PARAMETER, RESOURCE_VARIABLE, BINDING_VARIABLE -> true;
            case RECORD_COMPONENT, METHOD -> true;
            default -> false;
        };
    }

    /**
     * Finds what extends, implements or overrides the types and methods a file declares, among {@code javaFiles}: only
     * the files that may declare a subtype, as their text and syntax trees tell, are analysed. Throws
     * {@link CancellationException} when {@code cancelled} turns true.
     */
    public Inheritors inheritors(Path file,
                                 String text,
                                 Map<Path, String> unsaved,
                                 List<Path> javaFiles,
                                 BooleanSupplier cancelled) throws IOException {
        var sources = sources(unsaved);
        var origin = source(sources, file, text);
        var originTree = parse(task(sources, new DiagnosticCollector<>(), List.of(origin))).getFirst();
        var names = SubtypeCandidates.declaredNames(originTree);
        if (names.isEmpty()) {
            return Inheritors.NONE;
        }
        var candidates = subtypeCandidates(sources, origin, names, javaFiles, cancelled);
        var units = new ArrayList<JavaFileObject>();
        units.add(origin);
        units.addAll(candidates.files());
        // The origin's local classes are among the types whose inheritors are wanted.
        var inCode = candidates.inCode() || SubtypeCandidates.declaresInCode(originTree, candidates.names(), true);
        var task = task(sources, new DiagnosticCollector<>(), units);
        var parsed = inCode ? parseAndAnalyze(task, cancelled) : parseAndEnter(task, cancelled);
        var context = new Context(task);
        var targets = new ArrayList<TypeElement>();
        for (var unit : parsed) {
            if (origin.path.equals(context.pathOf(unit.getSourceFile()))) {
                for (var type : context.classes(List.of(unit))) {
                    if (!type.getSimpleName().isEmpty()) {
                        targets.add(type);
                    }
                }
            }
        }
        return new Inheritors(context.inheritors(targets, context.classes(parsed)), units.size());
    }

    /**
     * Finds what extends or implements the type named at {@code pos} in a file, or overrides or implements the method
     * named there, among {@code javaFiles}, as {@link #inheritors} does. Null when there is no type or method there.
     */
    public Implementations implementations(Path file,
                                           String text,
                                           Pos pos,
                                           Map<Path, String> unsaved,
                                           List<Path> javaFiles,
                                           BooleanSupplier cancelled) throws IOException {
        var offset = Lines.of(text).offset(pos);
        var sources = sources(unsaved);
        var origin = source(sources, file, text);
        var first = task(sources, new DiagnosticCollector<>(), List.of(origin));
        var firstContext = new Context(first);
        var target = firstContext.elementAt(parseAndAnalyze(first, cancelled).getFirst(), offset);
        if ((target instanceof ExecutableElement constructor) && (constructor.getKind() == ElementKind.CONSTRUCTOR)) {
            target = constructor.getEnclosingElement();
        }
        TypeElement type;
        String key;
        switch (target) {
            case TypeElement named -> {
                type = named;
                key = firstContext.key(named);
            }
            case ExecutableElement method when method.getEnclosingElement() instanceof TypeElement enclosing -> {
                type = enclosing;
                key = firstContext.key(method);
            }
            case null, default -> {
                return null;
            }
        }
        if (type.getSimpleName().isEmpty()) {
            return new Implementations(describe(target), List.of());
        }
        var candidates = subtypeCandidates(sources, origin, Set.of(type.getSimpleName().toString()), javaFiles, cancelled);
        var units = new ArrayList<JavaFileObject>();
        units.add(origin);
        units.addAll(candidates.files());
        var task = task(sources, new DiagnosticCollector<>(), units);
        // The origin was analysed above, but in another task: its anonymous subtypes count too.
        var originTree = parse(task(sources, new DiagnosticCollector<>(), List.of(origin))).getFirst();
        var inCode = candidates.inCode() || SubtypeCandidates.declaresInCode(originTree, candidates.names(), true);
        var parsed = inCode ? parseAndAnalyze(task, cancelled) : parseAndEnter(task, cancelled);
        var context = new Context(task);
        var found = context.typeNamed(firstContext.elements.getBinaryName(type).toString(), parsed);
        if (found == null) {
            return new Implementations(describe(target), List.of());
        }
        var inheritors = context.inheritors(List.of(found), context.classes(parsed));
        return new Implementations(describe(target), inheritors.get(key));
    }

    /**
     * The files that may declare a subtype, the simple names of the types whose subtypes are looked for, and whether a
     * file may declare one inside its code, as an anonymous or local class, so that javac must analyse the code to see
     * it.
     */
    private value record Candidates(List<SourceText> files, Set<String> names, boolean inCode) {
    }

    /**
     * The files among {@code javaFiles}, besides {@code origin}, that may declare a subtype of a type with one of
     * {@code names}: those whose text has the name, and whose syntax tree has it after {@code extends} or
     * {@code implements} or in an anonymous class. The classes they declare that way add their own names, until no file
     * adds one.
     */
    private Candidates subtypeCandidates(Map<Path, SourceText> sources,
                                               SourceText origin,
                                               Set<String> names,
                                               List<Path> javaFiles,
                                               BooleanSupplier cancelled) throws IOException {
        var wanted = new HashSet<String>(names);
        var searched = new HashSet<String>();
        var found = new LinkedHashMap<Path, SourceText>();
        var trees = new ArrayList<CompilationUnitTree>();
        var texts = new HashMap<Path, String>();
        while (!searched.containsAll(wanted)) {
            var fresh = new HashSet<String>(wanted);
            fresh.removeAll(searched);
            searched.addAll(fresh);
            var toParse = new ArrayList<JavaFileObject>();
            for (var javaFile : javaFiles) {
                if (cancelled.getAsBoolean()) {
                    throw new CancellationException();
                }
                var key = javaFile.toAbsolutePath().normalize();
                if (key.equals(origin.path) || found.containsKey(key)) {
                    continue;
                }
                var content = texts.get(key);
                if (content == null) {
                    var known = sources.get(key);
                    content = (known != null) ? known.content : read(key);
                    if (content == null) {
                        continue;
                    }
                    texts.put(key, content);
                }
                for (var name : fresh) {
                    if (containsWord(content, name)) {
                        toParse.add(source(sources, key, content));
                        break;
                    }
                }
            }
            if (toParse.isEmpty()) {
                continue;
            }
            for (var unit : parse(task(sources, new DiagnosticCollector<>(), toParse))) {
                var added = new HashSet<String>();
                // javac hands back its own wrapper of each file, so it is found again by its URI.
                var source = sources.get(Path.of(unit.getSourceFile().toUri()));
                if ((source != null) && SubtypeCandidates.declaresSubtype(unit, wanted, added)) {
                    found.put(source.path, source);
                    trees.add(unit);
                    wanted.addAll(added);
                }
            }
        }
        // Checked once every name is known: a file found for one name may hold an anonymous class of a name found later.
        var inCode = trees.stream().anyMatch(tree -> SubtypeCandidates.declaresInCode(tree, wanted, false));
        return new Candidates(List.copyOf(found.values()), Set.copyOf(wanted), inCode);
    }

    /**
     * Finds where the declaration named at {@code pos} in a file is used, among {@code javaFiles}: only the files that
     * have its name in them are analysed. Null when there is no name there, or nothing it refers to; throws
     * {@link CancellationException} when {@code cancelled} turns true, and {@link IOException} when javac cannot read what
     * it needs.
     */
    public Usages usages(Path file,
                         String text,
                         Pos pos,
                         Map<Path, String> unsaved,
                         List<Path> javaFiles,
                         BooleanSupplier cancelled) throws IOException {
        var lines = Lines.of(text);
        var offset = lines.offset(pos);
        var name = wordAt(text, offset);
        if (name == null) {
            return null;
        }
        var sources = sources(unsaved);
        var origin = source(sources, file, text);
        var units = new ArrayList<JavaFileObject>();
        units.add(origin);
        for (var javaFile : javaFiles) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
            var key = javaFile.toAbsolutePath().normalize();
            if (key.equals(origin.path)) {
                continue;
            }
            var known = sources.get(key);
            var content = (known != null) ? known.content : read(key);
            if ((content != null) && containsWord(content, name)) {
                units.add(source(sources, key, content));
            }
        }
        var task = task(sources, new DiagnosticCollector<>(), units);
        var parsed = parseAndAnalyze(task, cancelled);
        var context = new Context(task);
        CompilationUnitTree originUnit = null;
        for (var unit : parsed) {
            if (origin.path.equals(context.pathOf(unit.getSourceFile()))) {
                originUnit = unit;
            }
        }
        if (originUnit == null) {
            return null;
        }
        Element target = null;
        for (var use : context.names(originUnit)) {
            if ((use.start() <= offset) && (offset <= use.end())) {
                target = use.preferred(context.elements);
                if (offset < use.end()) {
                    break;
                }
            }
        }
        if (target == null) {
            return null;
        }
        var found = new ArrayList<Usage>();
        for (var unit : parsed) {
            var unitLines = context.lines(unit);
            var path = context.pathOf(unit.getSourceFile());
            for (var use : context.names(unit)) {
                var matches = target.equals(use.element()) || target.equals(use.constructor());
                if (!use.declaring() && matches && (path != null)) {
                    var start = unitLines.pos(use.start());
                    found.add(new Usage(path, start, unitLines.pos(use.end()), unitLines.line(start.line())));
                }
            }
        }
        found.sort(Comparator.comparing((Usage usage) -> usage.file().toString())
            .thenComparing(Usage::start, Comparator.comparingInt(Pos::line).thenComparingInt(Pos::column)));
        return new Usages(describe(target), found, units.size());
    }

    /**
     * One step of data flow (see {@link DataFlow}) from what is between {@code start} and {@code end} in a file, or at
     * {@code start} when they are the same. javac first analyses the file alone, to see what is there; when the step
     * needs other files (a parameter's callers, a field's assignments, a method's declaration elsewhere), it analyses it
     * again with those of {@code javaFiles} that have the name they need in them. Null when nothing there has a data
     * flow; throws {@link CancellationException} when {@code cancelled} turns true, and {@link IOException} when javac
     * cannot read what it needs.
     */
    public DataFlow dataFlow(Path file,
                             String text,
                             Pos start,
                             Pos end,
                             DataFlow.Direction direction,
                             Map<Path, String> unsaved,
                             List<Path> javaFiles,
                             BooleanSupplier cancelled) throws IOException {
        var lines = Lines.of(text);
        var from = lines.offset(start);
        var to = Math.max(from, lines.offset(end));
        var sources = sources(unsaved);
        var origin = source(sources, file, text);
        var first = task(sources, new DiagnosticCollector<>(), List.of(origin));
        var alone = parseAndAnalyze(first, cancelled);
        var flows = new DataFlows(new Context(first), alone);
        var word = flows.searchWord(alone.getFirst(), from, to, direction);
        if (word == null) {
            return flows.step(alone.getFirst(), from, to, direction);
        }
        var units = new ArrayList<JavaFileObject>();
        units.add(origin);
        for (var javaFile : javaFiles) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
            var key = javaFile.toAbsolutePath().normalize();
            if (key.equals(origin.path)) {
                continue;
            }
            var known = sources.get(key);
            var content = (known != null) ? known.content : read(key);
            if ((content != null) && containsWord(content, word)) {
                units.add(source(sources, key, content));
            }
        }
        if (units.size() == 1) {
            return flows.step(alone.getFirst(), from, to, direction);
        }
        var task = task(sources, new DiagnosticCollector<>(), units);
        var parsed = parseAndAnalyze(task, cancelled);
        var context = new Context(task);
        for (var unit : parsed) {
            if (origin.path.equals(context.pathOf(unit.getSourceFile()))) {
                return new DataFlows(context, parsed).step(unit, from, to, direction);
            }
        }
        return null;
    }

    /**
     * What the imports of a file whose text is {@code text} must supply, with the other files open in the editor as
     * {@code unsaved} has them; see {@link ImportNeeds}.
     */
    public ImportNeeds importNeeds(Path file, String text, Map<Path, String> unsaved, BooleanSupplier cancelled) throws IOException {
        var sources = sources(unsaved);
        var target = source(sources, file, text);
        var task = task(sources, new DiagnosticCollector<>(), List.of(target));
        var unit = parseAndAnalyze(task, cancelled).getFirst();
        return ImportNeeds.of(task, unit);
    }

    /**
     * What code completion offers at {@code pos} in a file whose text is {@code text}, with the other files open in the
     * editor as {@code unsaved} has them; see {@link JavaCompletion}.
     */
    public Completions complete(Path file, String text, Pos pos, Map<Path, String> unsaved) throws IOException {
        var lines = Lines.of(text);
        var prepared = JavaCompletion.prepare(text, lines.offset(pos));
        var sources = sources(unsaved);
        var target = source(sources, file, prepared.text());
        var task = task(sources, new DiagnosticCollector<>(), List.of(target));
        var unit = parse(task).getFirst();
        analyzeOnly(task, List.of(unit));
        var found = new JavaCompletion(task, setup.sourceRoots()).complete(unit);
        var importSpot = Completions.ImportSpot.in(text.lines().toList());
        return new Completions(lines.pos(prepared.start()), found.place(), found.items(), importSpot);
    }

    /**
     * What the call around {@code pos} can take, in a file whose text is {@code text}, with the other files open in the
     * editor as {@code unsaved} has them, and the names and documentation of libraries' parameters from {@code libraries};
     * null when there is no call there, or none javac knows a method for.
     */
    public ParameterInfo parameterInfo(Path file,
                                       String text,
                                       Pos pos,
                                       Map<Path, String> unsaved,
                                       SourceLookup libraries) throws IOException {
        var lines = Lines.of(text);
        var offset = lines.offset(pos);
        var call = CallSite.at(text, offset);
        if (call == null) {
            return null;
        }
        var sources = sources(unsaved);
        var target = source(sources, file, Calls.prepare(text, call, offset));
        var task = task(sources, new DiagnosticCollector<>(), List.of(target));
        var unit = parse(task).getFirst();
        analyzeOnly(task, List.of(unit));
        var context = new Context(task);
        return new Calls(context, sourceDocs(context, unsaved, libraries)).find(unit, lines.pos(call.open()), call);
    }

    /**
     * The documentation of what the name at {@code pos} in a file refers to, or, where there is no name, of the method
     * being called there; {@code libraries} gives the sources of libraries' classes. Null when there is neither.
     */
    public Documentation documentation(Path file,
                                       String text,
                                       Pos pos,
                                       Map<Path, String> unsaved,
                                       SourceLookup libraries) throws IOException {
        var sources = sources(unsaved);
        var target = source(sources, file, text);
        var task = task(sources, new DiagnosticCollector<>(), List.of(target));
        var unit = parse(task).getFirst();
        analyzeOnly(task, List.of(unit));
        var context = new Context(task);
        var offset = Lines.of(text).offset(pos);
        var element = context.namedAt(unit, offset);
        if (element != null) {
            return new Documenter(context, sourceDocs(context, unsaved, libraries)).document(element);
        }
        return callDocumentation(file, text, callAt(text, offset), sources, unsaved, libraries);
    }

    /**
     * The call whose name or arguments {@code offset} is in, or null.
     */
    private static CallSite callAt(String text, int offset) {
        var end = Math.min(offset, text.length());
        while ((end < text.length()) && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        var named = (end > 0) && Character.isJavaIdentifierPart(text.charAt(end - 1)) && (end < text.length()) && (text.charAt(end) == '(');
        return CallSite.at(text, named ? end + 1 : offset);
    }

    /**
     * The documentation of the method a call javac cannot resolve yet, as while it is typed, is most likely of.
     */
    private Documentation callDocumentation(Path file,
                                            String text,
                                            CallSite call,
                                            Map<Path, SourceText> sources,
                                            Map<Path, String> unsaved,
                                            SourceLookup libraries) throws IOException {
        if (call == null) {
            return null;
        }
        var target = source(sources, file, Calls.prepare(text, call, call.argumentStart()));
        var task = task(sources, new DiagnosticCollector<>(), List.of(target));
        var unit = parse(task).getFirst();
        analyzeOnly(task, List.of(unit));
        var context = new Context(task);
        var docs = sourceDocs(context, unsaved, libraries);
        var method = new Calls(context, docs).likeliest(unit, call);
        return (method == null) ? null : new Documenter(context, docs).document(method);
    }

    /**
     * The documentation of what a key names ({@link Documentation#key}), as it is seen from a file whose text is
     * {@code text}; null when there is no such thing.
     */
    public Documentation documentation(Path file,
                                       String text,
                                       String key,
                                       Map<Path, String> unsaved,
                                       SourceLookup libraries) throws IOException {
        var sources = sources(unsaved);
        var target = source(sources, file, text);
        var task = task(sources, new DiagnosticCollector<>(), List.of(target));
        parseAndEnter(task, () -> false);
        var context = new Context(task);
        var documenter = new Documenter(context, sourceDocs(context, unsaved, libraries));
        var element = documenter.links().element(key);
        return (element == null) ? null : documenter.document(element);
    }

    SourceDocs sourceDocs(Context context, Map<Path, String> unsaved, SourceLookup libraries) {
        var open = new HashMap<String, String>();
        unsaved.forEach((path, content) -> open.put(path.toAbsolutePath().normalize().toString(), content));
        return new SourceDocs(context, open, libraries, (name, content) -> {
            var alone = new SourceText(Path.of("/" + name), content);
            var options = List.of("--enable-preview", "--release", NEWEST);
            var task = (JavacTask) compiler.getTask(null, standard, new DiagnosticCollector<>(), options, null, List.of(alone));
            var unit = parse(task).getFirst();
            return new SourceDocs.Parsed(DocTrees.instance(task), unit);
        });
    }

    /**
     * The signatures of the classes {@code files} declare, as class files, with where their declarations are, read in
     * one go: javac reads the files and what their declarations name, but none of their code. A file whose
     * declarations name a type javac could not find gets none. Throws {@link CancellationException} when
     * {@code cancelled} turns true.
     */
    public List<Signatures.Written> signatures(List<Path> files, BooleanSupplier cancelled) throws IOException {
        var sources = sources(Map.of());
        var units = new ArrayList<JavaFileObject>();
        for (var file : files) {
            var text = read(file);
            if (text != null) {
                units.add(source(sources, file, text));
            }
        }
        if (units.isEmpty()) {
            return List.of();
        }
        var task = task(sources, new DiagnosticCollector<>(), units);
        var parsed = parseAndEnter(task, cancelled);
        var context = new Context(task);
        var writer = new SignatureWriter(task.getElements(), task.getTypes(), setup.release());
        var written = new ArrayList<Signatures.Written>();
        for (var unit : parsed) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
            var path = context.pathOf(unit.getSourceFile());
            if (path == null) {
                continue;
            }
            var classes = new LinkedHashMap<String, byte[]>();
            var positions = new HashMap<String, Pos>();
            var complete = true;
            try {
                for (var declaration : unit.getTypeDecls()) {
                    if (!(context.trees.getElement(TreePath.getPath(unit, declaration)) instanceof TypeElement type)) {
                        continue;
                    }
                    var classFiles = writer.write(type);
                    if (classFiles == null) {
                        complete = false;
                        break;
                    }
                    classes.putAll(classFiles);
                    context.positions(type, positions);
                }
            } catch (RuntimeException _) {
                // javac could not complete a class it needed (a broken class file, say): the file is read as source.
                complete = false;
            }
            written.add(new Signatures.Written(path, complete ? classes : null, complete ? positions : Map.of()));
        }
        return written;
    }

    /**
     * The packages the JDK's modules export to everyone, for the release, read once: a class of the JDK in another
     * package is its own business. Empty for a release before modules.
     */
    public Set<String> exportedPackages() throws IOException {
        if (exportedPackages == null) {
            // javac wants a file to compile: an empty class stands in.
            var sources = sources(Map.of());
            var stand = source(sources, Path.of("Decaf4jModules.java").toAbsolutePath(), "class Decaf4jModules {\n}\n");
            var task = task(sources, new DiagnosticCollector<>(), List.of(stand));
            task.analyze();
            var exported = new HashSet<String>();
            for (var module : task.getElements().getAllModuleElements()) {
                for (var exports : ElementFilter.exportsIn(module.getDirectives())) {
                    if (exports.getTargetModules() == null) {
                        exported.add(exports.getPackage().getQualifiedName().toString());
                    }
                }
            }
            exportedPackages = Set.copyOf(exported);
        }
        return exportedPackages;
    }

    @Override
    public void close() throws IOException {
        standard.close();
    }

    /**
     * Renames what is named at {@code pos} in a file to {@code newName}, wherever {@code javaFiles} use it (see
     * {@link Rename}); null when nothing there can be renamed.
     */
    public Refactoring rename(Path file,
                              String text,
                              Pos pos,
                              String newName,
                              Map<Path, String> unsaved,
                              List<Path> javaFiles,
                              BooleanSupplier cancelled) throws IOException {
        return new Rename(this, file, text, unsaved, javaFiles, cancelled).rename(pos, newName);
    }

    /**
     * What Rename would rename at {@code pos} in a file, for its dialog; null when nothing there can be renamed.
     */
    public Rename.Target renameTarget(Path file, String text, Pos pos, Map<Path, String> unsaved) throws IOException {
        return new Rename(this, file, text, unsaved, List.of(), () -> false).target(pos);
    }

    /**
     * What extracting the expression selected (or at {@code start} with no selection) would take out, for its dialog;
     * throws {@link IllegalArgumentException}, saying why, when it cannot be extracted.
     */
    public Extract.Proposal extractProposal(Path file,
                                            String text,
                                            Extract.Kind kind,
                                            Pos start,
                                            Pos end,
                                            Map<Path, String> unsaved) throws IOException {
        return new Extract(this, file, text, unsaved, () -> false).propose(kind, start, end);
    }

    /**
     * Extracts the expression selected (or at {@code start} with no selection) to a variable, constant or field named
     * {@code name} (see {@link Extract}), replacing the other occurrences of the same code too when {@code replaceAll}.
     */
    public Refactoring extract(Path file,
                               String text,
                               Extract.Kind kind,
                               Pos start,
                               Pos end,
                               String name,
                               boolean replaceAll,
                               Map<Path, String> unsaved,
                               BooleanSupplier cancelled) throws IOException {
        return new Extract(this, file, text, unsaved, cancelled).extract(kind, start, end, name, replaceAll);
    }

    /**
     * What Inline would inline at {@code pos}, for its dialog; throws {@link IllegalArgumentException}, saying why, when
     * nothing there can be inlined.
     */
    public Inline.Target inlineTarget(Path file,
                                      String text,
                                      Pos pos,
                                      Map<Path, String> unsaved,
                                      List<Path> javaFiles,
                                      BooleanSupplier cancelled) throws IOException {
        return new Inline(this, file, text, unsaved, javaFiles, cancelled).target(pos);
    }

    /**
     * Inlines the variable, field or method named at {@code pos} (see {@link Inline}): everywhere, taking its
     * declaration away, or only at the use at {@code pos} when {@code thisUseOnly}.
     */
    public Refactoring inline(Path file,
                              String text,
                              Pos pos,
                              boolean thisUseOnly,
                              Map<Path, String> unsaved,
                              List<Path> javaFiles,
                              BooleanSupplier cancelled) throws IOException {
        return new Inline(this, file, text, unsaved, javaFiles, cancelled).inline(pos, thisUseOnly);
    }

    /**
     * The signature of the method or constructor named at {@code pos}, for Change Signature's dialog; throws
     * {@link IllegalArgumentException}, saying why, when there is none there that can change.
     */
    public ChangeSignature.Current signature(Path file,
                                             String text,
                                             Pos pos,
                                             Map<Path, String> unsaved,
                                             List<Path> javaFiles,
                                             BooleanSupplier cancelled) throws IOException {
        return new ChangeSignature(this, file, text, unsaved, javaFiles, cancelled).current(pos);
    }

    /**
     * Changes the signature of the method or constructor named at {@code pos} as {@code spec} says (see
     * {@link ChangeSignature}).
     */
    public Refactoring changeSignature(Path file,
                                       String text,
                                       Pos pos,
                                       ChangeSignature.Spec spec,
                                       Map<Path, String> unsaved,
                                       List<Path> javaFiles,
                                       BooleanSupplier cancelled) throws IOException {
        return new ChangeSignature(this, file, text, unsaved, javaFiles, cancelled).change(pos, spec);
    }

    /**
     * Extracts the expression selected (or at {@code start}) to a new parameter of its method named {@code name}, which
     * the calls pass the expression for (see {@link ChangeSignature#extractParameter}).
     */
    public Refactoring extractParameter(Path file,
                                        String text,
                                        Pos start,
                                        Pos end,
                                        String name,
                                        Map<Path, String> unsaved,
                                        List<Path> javaFiles,
                                        BooleanSupplier cancelled) throws IOException {
        return new ChangeSignature(this, file, text, unsaved, javaFiles, cancelled).extractParameter(start, end, name);
    }

    /**
     * What extracting the selection to a method would make, for Extract Method's dialog; throws
     * {@link IllegalArgumentException}, saying why, when it cannot be extracted.
     */
    public ExtractMethod.Proposal extractMethodProposal(Path file,
                                                        String text,
                                                        Pos start,
                                                        Pos end,
                                                        Map<Path, String> unsaved) throws IOException {
        return new ExtractMethod(this, file, text, unsaved, () -> false).propose(start, end);
    }

    /**
     * Extracts the statements or expression selected to a method named {@code name} (see {@link ExtractMethod}).
     */
    public Refactoring extractMethod(Path file,
                                     String text,
                                     Pos start,
                                     Pos end,
                                     String name,
                                     Map<Path, String> unsaved,
                                     BooleanSupplier cancelled) throws IOException {
        return new ExtractMethod(this, file, text, unsaved, cancelled).extract(start, end, name);
    }

    /**
     * What {@link Generate} can write at {@code pos}, for its dialog; throws {@link IllegalArgumentException}, saying why,
     * when it can write nothing there. {@code libraries} give library methods' parameters their names.
     */
    public Generate.Proposal generateProposal(Path file,
                                              String text,
                                              Generate.Kind kind,
                                              Pos pos,
                                              Map<Path, String> unsaved,
                                              SourceLookup libraries) throws IOException {
        return new Generate(this, file, text, unsaved, libraries, () -> false).propose(kind, pos);
    }

    /**
     * Writes the members {@code chosen}, by the ids their {@link Generate.Choice}s have, into the class at {@code pos}.
     */
    public Generated generate(Path file,
                              String text,
                              Generate.Kind kind,
                              Pos pos,
                              List<String> chosen,
                              Map<Path, String> unsaved,
                              SourceLookup libraries,
                              BooleanSupplier cancelled) throws IOException {
        return new Generate(this, file, text, unsaved, libraries, cancelled).generate(kind, pos, chosen);
    }

    /**
     * What could be created for the name at {@code pos}, which javac could not resolve (see {@link Create}).
     */
    public List<Generated> creations(Path file, String text, Pos pos, Map<Path, String> unsaved, BooleanSupplier cancelled)
        throws IOException {
        return new Create(this, file, text, unsaved, cancelled).creations(pos);
    }

    /**
     * What Move would move from a file, for its dialog: its class; throws {@link IllegalArgumentException}, saying why,
     * when it cannot be moved.
     */
    public MoveClass.Target moveTarget(Path file, String text, Pos pos, Map<Path, String> unsaved) throws IOException {
        return new MoveClass(this, file, text, unsaved, List.of(), () -> false).target(pos);
    }

    /**
     * Moves a file's class to {@code targetPackage} (see {@link MoveClass}).
     */
    public Refactoring moveClass(Path file,
                                 String text,
                                 Pos pos,
                                 String targetPackage,
                                 Map<Path, String> unsaved,
                                 List<Path> javaFiles,
                                 BooleanSupplier cancelled) throws IOException {
        return new MoveClass(this, file, text, unsaved, javaFiles, cancelled).move(pos, targetPackage);
    }

    /**
     * javac's analysis of some files together, for the refactorings: their trees, what their names refer to, their doc
     * comments, and the errors javac found in them.
     */
    final class Batch {

        final Context context;
        final DocTrees docs;
        final List<CompilationUnitTree> units;
        private final DiagnosticCollector<JavaFileObject> diagnostics;

        private Batch(JavacTask task, List<CompilationUnitTree> units, DiagnosticCollector<JavaFileObject> diagnostics) {
            context = new Context(task);
            docs = DocTrees.instance(task);
            this.units = units;
            this.diagnostics = diagnostics;
        }

        /**
         * The file's tree, or null when it is not one of the files analysed.
         */
        CompilationUnitTree unit(Path file) {
            var key = file.toAbsolutePath().normalize();
            for (var unit : units) {
                if (key.equals(path(unit))) {
                    return unit;
                }
            }
            return null;
        }

        Path path(CompilationUnitTree unit) {
            return context.pathOf(unit.getSourceFile());
        }

        String text(CompilationUnitTree unit) {
            return context.lines(unit).text;
        }

        /**
         * The errors javac found in a file, each as its line (from 1) and message.
         */
        List<String> errors(Path file) {
            var key = file.toAbsolutePath().normalize();
            var found = new ArrayList<String>();
            for (var diagnostic : diagnostics.getDiagnostics()) {
                var source = diagnostic.getSource();
                if ((diagnostic.getKind() == Diagnostic.Kind.ERROR) && (source != null) && key.equals(context.pathOf(source))) {
                    found.add(diagnostic.getLineNumber() + ": " + diagnostic.getMessage(null));
                }
            }
            return found;
        }
    }

    /**
     * Analyses {@code texts}, files by their texts, together, with the other files open in the editor as {@code unsaved}
     * has them and without reading the {@code hidden} files.
     */
    Batch analyseTogether(Map<Path, String> texts, Map<Path, String> unsaved, Set<Path> hidden, BooleanSupplier cancelled)
        throws IOException {
        var sources = sources(unsaved);
        var units = new ArrayList<JavaFileObject>();
        for (var entry : texts.entrySet()) {
            units.add(source(sources, entry.getKey(), entry.getValue()));
        }
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var task = task(sources, diagnostics, units, List.of(), hidden);
        return new Batch(task, parseAndAnalyze(task, cancelled), diagnostics);
    }

    /**
     * A file with the text given, and those of {@code javaFiles} that have {@code word} in them as a whole word, by their
     * texts: as the editor has them when open, else as they are on disk.
     */
    static Map<Path, String> filesNaming(Path file,
                                         String text,
                                         String word,
                                         Map<Path, String> unsaved,
                                         List<Path> javaFiles,
                                         BooleanSupplier cancelled) {
        var found = new LinkedHashMap<Path, String>();
        var origin = file.toAbsolutePath().normalize();
        found.put(origin, text);
        var open = new HashMap<Path, String>();
        unsaved.forEach((path, content) -> open.put(path.toAbsolutePath().normalize(), content));
        for (var javaFile : javaFiles) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
            var key = javaFile.toAbsolutePath().normalize();
            if (found.containsKey(key)) {
                continue;
            }
            var content = open.containsKey(key) ? open.get(key) : read(key);
            if ((content != null) && containsWord(content, word)) {
                found.put(key, content);
            }
        }
        return found;
    }

    private JavacTask task(Map<Path, SourceText> sources, DiagnosticCollector<JavaFileObject> diagnostics, List<JavaFileObject> units) {
        return task(sources, diagnostics, units, List.of());
    }

    /**
     * A javac task for {@code units}, given the setup's options and then {@code more}.
     */
    private JavacTask task(Map<Path, SourceText> sources,
                           DiagnosticCollector<JavaFileObject> diagnostics,
                           List<JavaFileObject> units,
                           List<String> more) {
        return task(sources, diagnostics, units, more, Set.of());
    }

    /**
     * A javac task for {@code units}, given the setup's options and then {@code more}, that does not read the
     * {@code hidden} files from the source roots: files a refactoring moves away.
     */
    private JavacTask task(Map<Path, SourceText> sources,
                           DiagnosticCollector<JavaFileObject> diagnostics,
                           List<JavaFileObject> units,
                           List<String> more,
                           Set<Path> hidden) {
        if (signatures != null) {
            signatures.refresh();
        }
        var fileManager = new Sources(standard, sources, setup.sourceRoots(), hidden);
        var options = new ArrayList<>(setup.options());
        options.addAll(more);
        return (JavacTask) compiler.getTask(null, fileManager, diagnostics, options, null, units);
    }

    /**
     * Parses and analyses a task's files, throwing {@link CancellationException} when {@code cancelled} turns true. javac
     * asks at each step of each file it reads, and hands back what the check throws wrapped in a
     * {@link RuntimeException}, which is taken off.
     */
    private static List<CompilationUnitTree> parseAndAnalyze(JavacTask task, BooleanSupplier cancelled) throws IOException {
        task.addTaskListener(new TaskListener() {
            @Override
            public void started(TaskEvent event) {
                if (cancelled.getAsBoolean()) {
                    throw new CancellationException();
                }
            }
        });
        try {
            var units = parse(task);
            analyzeOnly(task, units);
            return units;
        } catch (RuntimeException e) {
            if (e.getCause() instanceof CancellationException cancellation) {
                throw cancellation;
            }
            throw e;
        }
    }

    /**
     * javac's own task class, whose {@code analyze} takes the classes to analyse; null when it cannot be called, as
     * when java was not started with {@code --add-exports jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED}.
     */
    private static final Method ANALYZE_CLASSES = analyzeClasses();

    /**
     * Whether javac analyses only the files it is given, as it can when java was started with decaf4j's flags.
     */
    static boolean analysesOnlyItsFiles() {
        return ANALYZE_CLASSES != null;
    }

    private static Method analyzeClasses() {
        try {
            var taskClass = Class.forName("com.sun.tools.javac.api.JavacTaskImpl");
            var exported = taskClass.getModule().isExported(taskClass.getPackageName(), JavaAnalyzer.class.getModule());
            return exported ? taskClass.getMethod("analyze", Iterable.class) : null;
        } catch (ReflectiveOperationException | RuntimeException _) {
            return null;
        }
    }

    /**
     * Analyses the code of {@code units}, which javac was given, and not that of the other files it reads from the source
     * roots for what they declare: {@link JavacTask#analyze()} analyses every file javac read, which in a large project
     * is thousands for one file, and seconds of work. javac's public API cannot say which classes to analyse, so its
     * task's own method is called, where java lets it be; else everything is analysed, as before.
     */
    private static void analyzeOnly(JavacTask task, List<CompilationUnitTree> units) throws IOException {
        if ((ANALYZE_CLASSES == null) || !ANALYZE_CLASSES.getDeclaringClass().isInstance(task)) {
            task.analyze();
            return;
        }
        // Looking a type up makes javac enter the files parsed, so their classes have elements.
        task.getElements().getTypeElement("java.lang.Object");
        var trees = Trees.instance(task);
        var classes = new ArrayList<Element>();
        for (var unit : units) {
            for (var declaration : unit.getTypeDecls()) {
                var element = trees.getElement(TreePath.getPath(unit, declaration));
                if (element != null) {
                    classes.add(element);
                }
            }
        }
        try {
            ANALYZE_CLASSES.invoke(task, classes);
        } catch (InvocationTargetException e) {
            switch (e.getCause()) {
                case IOException io -> throw io;
                case RuntimeException runtime -> throw runtime;
                case Error error -> throw error;
                case null, default -> throw new IllegalStateException(e.getCause());
            }
        } catch (IllegalAccessException _) {
            task.analyze();
        }
    }

    /**
     * Parses a task's files and enters their classes, so that their members and supertypes are known, without analysing
     * the code in them, which is most of javac's work and pulls in every type the code uses.
     */
    private static List<CompilationUnitTree> parseAndEnter(JavacTask task, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
        var units = parse(task);
        // Looking a type up makes javac enter the files parsed first, as an annotation processor would see them.
        task.getElements().getTypeElement("java.lang.Object");
        return units;
    }

    private static List<CompilationUnitTree> parse(JavacTask task) throws IOException {
        var units = new ArrayList<CompilationUnitTree>();
        task.parse().forEach(units::add);
        return units;
    }

    /**
     * The texts of the files open in the editor, by path, as javac reads them.
     */
    private static Map<Path, SourceText> sources(Map<Path, String> unsaved) {
        var sources = new LinkedHashMap<Path, SourceText>();
        for (var entry : unsaved.entrySet()) {
            source(sources, entry.getKey(), entry.getValue());
        }
        return sources;
    }

    private static SourceText source(Map<Path, SourceText> sources, Path file, String text) {
        var key = file.toAbsolutePath().normalize();
        var source = new SourceText(key, text);
        sources.put(key, source);
        return source;
    }

    static String read(Path file) {
        try {
            if (Files.size(file) > 5_000_000) {
                return null;
            }
            return Document.readText(file).content();
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    private static List<Path> existing(List<Path> paths) {
        return paths.stream().filter(Files::exists).toList();
    }

    /**
     * Where to underline a problem from: javac gives a member select ({@code shop.cost}) from its start, with the dot as
     * the place it means, so the name after the dot is underlined rather than the whole expression.
     */
    static long nameAfterDot(String text, long start, long preferred, long end) {
        if ((preferred <= start) || (preferred >= end) || (preferred >= text.length()) || (text.charAt((int) preferred) != '.')) {
            return start;
        }
        var name = preferred + 1;
        while ((name < end) && Character.isWhitespace(text.charAt((int) name))) {
            name++;
        }
        return (name < end) ? name : start;
    }

    /**
     * The Java name around an offset (a caret just after it counts), or null.
     */
    static String wordAt(CharSequence text, int offset) {
        var start = Math.min(offset, text.length());
        while ((start > 0) && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        var end = Math.min(offset, text.length());
        while ((end < text.length()) && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        return (end > start) ? text.subSequence(start, end).toString() : null;
    }

    private static boolean containsWord(String text, String word) {
        return wordIndex(text, word, 0, text.length()) >= 0;
    }

    /**
     * Where {@code word} first stands as a whole word between {@code from} and {@code to}, or -1.
     */
    static int wordIndex(CharSequence text, String word, int from, int to) {
        var content = text.toString();
        var index = content.indexOf(word, Math.max(0, from));
        while ((index >= 0) && (index + word.length() <= to)) {
            var before = (index == 0) || !Character.isJavaIdentifierPart(content.charAt(index - 1));
            var afterIndex = index + word.length();
            var after = (afterIndex >= content.length()) || !Character.isJavaIdentifierPart(content.charAt(afterIndex));
            if (before && after) {
                return index;
            }
            index = content.indexOf(word, index + 1);
        }
        return -1;
    }

    /**
     * A declaration's kind and name for the status bar: {@code method print(String) in Shop}, {@code field price: int
     * in Shop}, {@code class app.Shop}, {@code parameter extra: int}.
     */
    static String describe(Element element) {
        var kind = element.getKind().name().toLowerCase().replace('_', ' ');
        var enclosing = element.getEnclosingElement();
        var in = ((enclosing instanceof TypeElement type)) ? " in " + type.getSimpleName() : "";
        return switch (element) {
            case TypeElement type -> kind + " " + type.getQualifiedName();
            case ExecutableElement method -> {
                var parameters = method.getParameters().stream().map(parameter -> simple(parameter.asType())).toList();
                var name = (method.getKind() == ElementKind.CONSTRUCTOR) ? enclosing.getSimpleName() : method.getSimpleName();
                var where = (method.getKind() == ElementKind.CONSTRUCTOR) ? "" : in;
                yield kind + " " + name + "(" + String.join(", ", parameters) + ")" + where;
            }
            default -> kind + " " + element.getSimpleName() + ": " + simple(element.asType()) + in;
        };
    }

    static String simple(TypeMirror type) {
        return type.toString().replaceAll("(?:[\\w$]+\\.)+([\\w$]+)", "$1");
    }

    /**
     * A name in a file: its offsets, what it refers to, the constructor when it names the class of a {@code new}, and
     * whether it is where that is declared.
     */
    value record NameUse(int start, int end, Element element, Element constructor, boolean declaring) {

        /**
         * What going to the name's declaration goes to: a constructor written in the source for the class of a
         * {@code new}, else what the name refers to.
         */
        Element preferred(Elements elements) {
            if ((constructor != null) && (elements.getOrigin(constructor) == Elements.Origin.EXPLICIT)) {
                return constructor;
            }
            return element;
        }
    }

    /**
     * One javac task's trees and elements, and the text of its files by lines.
     */
    final class Context {

        final Trees trees;
        final SourcePositions positions;
        final Elements elements;
        final Types types;
        private final Map<CompilationUnitTree, Lines> lines = new HashMap<>();

        Context(JavacTask task) {
            trees = Trees.instance(task);
            positions = trees.getSourcePositions();
            elements = task.getElements();
            types = task.getTypes();
        }

        /**
         * What the name at an offset of a file refers to (a name just before the offset counts), or null.
         */
        Element elementAt(CompilationUnitTree unit, int offset) {
            Element found = null;
            for (var use : names(unit)) {
                if ((use.start() <= offset) && (offset <= use.end())) {
                    found = use.element();
                    if (offset < use.end()) {
                        break;
                    }
                }
            }
            return found;
        }

        /**
         * What the name at an offset refers to, as documentation is asked for it: the constructor for the class of a
         * {@code new}, which has a documentation of its own; null when there is no name javac could resolve.
         */
        Element namedAt(CompilationUnitTree unit, int offset) {
            Element found = null;
            for (var use : names(unit)) {
                var known = use.element().asType().getKind() != TypeKind.ERROR;
                if (known && (use.start() <= offset) && (offset <= use.end())) {
                    var constructor = use.constructor();
                    found = ((constructor != null) && !use.declaring()) ? constructor : use.element();
                    if (offset < use.end()) {
                        break;
                    }
                }
            }
            return found;
        }

        /**
         * The types and methods a file declares, with what they extend, implement or override.
         */
        List<Member> members(CompilationUnitTree unit) {
            var found = new ArrayList<Member>();
            var unitLines = lines(unit);
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitClass(ClassTree tree, Void unused) {
                    if ((trees.getElement(getCurrentPath()) instanceof TypeElement type) && !type.getSimpleName().isEmpty()) {
                        var supers = new ArrayList<Declaration>();
                        var written = new ArrayList<TypeMirror>(type.getInterfaces());
                        written.addFirst(type.getSuperclass());
                        for (var supertype : written) {
                            if ((types.asElement(supertype) instanceof TypeElement superElement) && !isImplicitSuperclass(superElement)) {
                                addDeclaration(supers, superElement);
                            }
                        }
                        add(tree, type, inheritable(type), isAbstract(type), false, supers);
                    }
                    return super.visitClass(tree, unused);
                }

                @Override
                public Void visitMethod(MethodTree tree, Void unused) {
                    var element = trees.getElement(getCurrentPath());
                    var explicit = (element != null) && (elements.getOrigin(element) == Elements.Origin.EXPLICIT);
                    if (explicit && (element instanceof ExecutableElement method) && (method.getKind() == ElementKind.METHOD)) {
                        var supers = new ArrayList<Declaration>();
                        var implementsOnly = true;
                        for (var overridden : overridden(method)) {
                            addDeclaration(supers, overridden);
                            implementsOnly &= overridden.getModifiers().contains(Modifier.ABSTRACT);
                        }
                        var isAbstract = method.getModifiers().contains(Modifier.ABSTRACT);
                        add(tree, method, inheritable(method), isAbstract, implementsOnly && !supers.isEmpty(), supers);
                    }
                    return super.visitMethod(tree, unused);
                }

                private void add(Tree tree,
                                 Element element,
                                 boolean inheritable,
                                 boolean isAbstract,
                                 boolean implementsOnly,
                                 List<Declaration> supers) {
                    if (!(declaration(element) instanceof Declaration.InSource(_, var name, _))) {
                        return;
                    }
                    var start = unitLines.pos(positions.getStartPosition(tree));
                    var end = unitLines.pos(positions.getEndPosition(tree));
                    var kind = (element instanceof TypeElement) ? Member.Kind.TYPE : Member.Kind.METHOD;
                    found.add(new Member(key(element), kind, name, start, end, inheritable, isAbstract, implementsOnly, supers));
                }

                private void addDeclaration(List<Declaration> supers, Element element) {
                    var declaration = declaration(element);
                    if ((declaration != null) && !supers.contains(declaration)) {
                        supers.add(declaration);
                    }
                }
            }.scan(unit, null);
            return found;
        }

        /**
         * The classes a file's units declare, named and anonymous, in the order they appear.
         */
        List<TypeElement> classes(List<CompilationUnitTree> units) {
            var found = new ArrayList<TypeElement>();
            for (var unit : units) {
                new TreePathScanner<Void, Void>() {
                    @Override
                    public Void visitClass(ClassTree tree, Void unused) {
                        if (trees.getElement(getCurrentPath()) instanceof TypeElement type) {
                            found.add(type);
                        }
                        return super.visitClass(tree, unused);
                    }
                }.scan(unit, null);
            }
            return found;
        }

        /**
         * The type a binary name names, among the classes of {@code units} first (so a local class is found too), else as
         * javac finds it; null when there is none.
         */
        TypeElement typeNamed(String binaryName, List<CompilationUnitTree> units) {
            for (var type : classes(units)) {
                if (!type.getSimpleName().isEmpty() && elements.getBinaryName(type).contentEquals(binaryName)) {
                    return type;
                }
            }
            return elements.getTypeElement(binaryName.replace('$', '.'));
        }

        /**
         * For each of {@code targets} and each of their methods that something could extend, implement or override, by
         * {@link Member#key}: those of {@code classes} that do, in order of file and position. Members that nothing
         * inherits from are left out.
         */
        ListMultimap<String, Declaration.InSource> inheritors(List<TypeElement> targets, List<TypeElement> classes) {
            var found = MultimapBuilder.linkedHashKeys().arrayListValues().<String, Declaration.InSource>build();
            for (var target : targets) {
                if (!inheritable(target)) {
                    continue;
                }
                var erased = types.erasure(target.asType());
                var subtypes = new ArrayList<TypeElement>();
                for (var type : classes) {
                    if ((type != target) && types.isSubtype(types.erasure(type.asType()), erased)) {
                        subtypes.add(type);
                    }
                }
                put(found, key(target), subtypes.stream().map(this::inheritorDeclaration).toList());
                for (var method : ElementFilter.methodsIn(target.getEnclosedElements())) {
                    if (!inheritable(method)) {
                        continue;
                    }
                    var overriders = new ArrayList<Declaration.InSource>();
                    for (var subtype : subtypes) {
                        for (var candidate : ElementFilter.methodsIn(subtype.getEnclosedElements())) {
                            var sameName = candidate.getSimpleName().equals(method.getSimpleName());
                            if (sameName && elements.overrides(candidate, method, subtype) && (declaration(candidate) instanceof Declaration.InSource at)) {
                                overriders.add(at);
                            }
                        }
                    }
                    put(found, key(method), overriders);
                }
            }
            return found;
        }

        private static void put(ListMultimap<String, Declaration.InSource> found, String key, List<Declaration.InSource> inheritors) {
            found.putAll(key, inheritors.stream().filter(Objects::nonNull).distinct().sorted(IN_ORDER).toList());
        }

        /**
         * Where a subtype is declared: at its name, or, for an anonymous class, at the {@code new} that makes it.
         */
        private Declaration.InSource inheritorDeclaration(TypeElement type) {
            if (!type.getSimpleName().isEmpty()) {
                return (declaration(type) instanceof Declaration.InSource at) ? at : null;
            }
            var path = trees.getPath(type);
            if ((path == null) || (path.getCompilationUnit() == null)) {
                return null;
            }
            var unit = path.getCompilationUnit();
            var file = pathOf(unit.getSourceFile());
            var made = path.getParentPath().getLeaf();
            var start = positions.getStartPosition((made instanceof NewClassTree) ? made : path.getLeaf());
            var from = type.getInterfaces().isEmpty() ? type.getSuperclass() : type.getInterfaces().getFirst();
            return (file == null) ? null : new Declaration.InSource(file, lines(unit).pos(start), "anonymous " + simple(from));
        }

        /**
         * The methods a method overrides or implements: on each path up its type's supertypes, the nearest.
         */
        List<ExecutableElement> overridden(ExecutableElement method) {
            var found = new ArrayList<ExecutableElement>();
            if (!(method.getEnclosingElement() instanceof TypeElement type) || method.getModifiers().contains(Modifier.STATIC)) {
                return found;
            }
            var seen = new HashSet<TypeElement>();
            var waiting = new ArrayList<TypeMirror>(types.directSupertypes(type.asType()));
            while (!waiting.isEmpty()) {
                var supertype = waiting.removeFirst();
                if (!(types.asElement(supertype) instanceof TypeElement superElement) || !seen.add(superElement)) {
                    continue;
                }
                ExecutableElement hit = null;
                for (var candidate : ElementFilter.methodsIn(superElement.getEnclosedElements())) {
                    if (candidate.getSimpleName().equals(method.getSimpleName()) && elements.overrides(method, candidate, type)) {
                        hit = candidate;
                        break;
                    }
                }
                if (hit == null) {
                    waiting.addAll(types.directSupertypes(supertype));
                } else if (!found.contains(hit)) {
                    found.add(hit);
                }
            }
            return found;
        }

        /**
         * A type's or method's name that stays the same from one analysis to the next: the type's binary name, and for a
         * method its type's, its name and its parameters' erased types.
         */
        String key(Element element) {
            if (element instanceof TypeElement type) {
                return elements.getBinaryName(type).toString();
            }
            if ((element instanceof ExecutableElement method) && (method.getEnclosingElement() instanceof TypeElement type)) {
                var parameters = method.getParameters().stream().map(parameter -> types.erasure(parameter.asType()).toString()).toList();
                return elements.getBinaryName(type) + "#" + method.getSimpleName() + "(" + String.join(",", parameters) + ")";
            }
            return element.toString();
        }

        /**
         * Whether something could extend or implement a type: a class or interface that is not final (a record or an enum
         * is).
         */
        private static boolean inheritable(TypeElement type) {
            var kind = type.getKind();
            return ((kind == ElementKind.CLASS) || (kind == ElementKind.INTERFACE)) && !type.getModifiers().contains(Modifier.FINAL);
        }

        /**
         * Whether something could override a method: one that is not static, private or final, in a type that is
         * inheritable.
         */
        private static boolean inheritable(ExecutableElement method) {
            var modifiers = method.getModifiers();
            var free = !modifiers.contains(Modifier.STATIC) && !modifiers.contains(Modifier.PRIVATE) && !modifiers.contains(Modifier.FINAL);
            return free && (method.getKind() == ElementKind.METHOD) && (method.getEnclosingElement() instanceof TypeElement type) && inheritable(type);
        }

        private static boolean isAbstract(TypeElement type) {
            return (type.getKind() == ElementKind.INTERFACE) || type.getModifiers().contains(Modifier.ABSTRACT);
        }

        /**
         * Whether a type is a superclass every class of its kind has without naming it: {@code Object}, {@code Record},
         * {@code Enum}.
         */
        private static boolean isImplicitSuperclass(TypeElement type) {
            var name = type.getQualifiedName().toString();
            return name.equals("java.lang.Object") || name.equals("java.lang.Record") || name.equals("java.lang.Enum");
        }

        Lines lines(CompilationUnitTree unit) {
            return lines.computeIfAbsent(unit, _ -> {
                try {
                    return Lines.of(unit.getSourceFile().getCharContent(true));
                } catch (IOException e) {
                    return Lines.of("");
                }
            });
        }

        Path pathOf(FileObject file) {
            if (file instanceof SourceText source) {
                return source.path;
            }
            try {
                return standard.asPath(file).toAbsolutePath().normalize();
            } catch (RuntimeException _) {
                var uri = file.toUri();
                return "file".equals(uri.getScheme()) ? Path.of(uri) : null;
            }
        }

        /**
         * Every name in a file that refers to something, with what it refers to, in the order they appear.
         */
        List<NameUse> names(CompilationUnitTree unit) {
            var found = new ArrayList<NameUse>();
            var seen = new HashSet<Long>();
            var text = lines(unit).text;
            new TreePathScanner<Void, Void>() {

                @Override
                public Void visitIdentifier(IdentifierTree tree, Void unused) {
                    var name = tree.getName().toString();
                    var invoked = getCurrentPath().getParentPath().getLeaf() instanceof MethodInvocationTree;
                    if (!name.equals("this") || invoked) {
                        add(getCurrentPath(), (int) positions.getStartPosition(tree), (int) positions.getEndPosition(tree), false);
                    }
                    return null;
                }

                @Override
                public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
                    super.visitMemberSelect(tree, unused);
                    var name = tree.getIdentifier().toString();
                    if (!name.equals("class")) {
                        var end = (int) positions.getEndPosition(tree);
                        var start = lastWord(text, name, (int) positions.getStartPosition(tree), end);
                        add(getCurrentPath(), start, (start < 0) ? -1 : start + name.length(), false);
                    }
                    return null;
                }

                @Override
                public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
                    super.visitMemberReference(tree, unused);
                    var name = tree.getName().contentEquals("<init>") ? "new" : tree.getName().toString();
                    var end = (int) positions.getEndPosition(tree);
                    var start = lastWord(text, name, (int) positions.getStartPosition(tree), end);
                    add(getCurrentPath(), start, (start < 0) ? -1 : start + name.length(), false);
                    return null;
                }

                @Override
                public Void visitClass(ClassTree tree, Void unused) {
                    declared(tree, tree.getSimpleName().toString());
                    return super.visitClass(tree, unused);
                }

                @Override
                public Void visitMethod(MethodTree tree, Void unused) {
                    var element = trees.getElement(getCurrentPath());
                    if ((element != null) && (elements.getOrigin(element) == Elements.Origin.EXPLICIT)) {
                        var constructor = tree.getName().contentEquals("<init>");
                        declared(tree, constructor ? element.getEnclosingElement().getSimpleName().toString() : tree.getName().toString());
                    }
                    return super.visitMethod(tree, unused);
                }

                @Override
                public Void visitVariable(VariableTree tree, Void unused) {
                    declared(tree, tree.getName().toString());
                    return super.visitVariable(tree, unused);
                }

                private void declared(Tree tree, String name) {
                    if (name.isEmpty()) {
                        return;
                    }
                    var start = wordIndex(text, name, nameSearchStart(tree), (int) positions.getEndPosition(tree));
                    add(getCurrentPath(), start, (start < 0) ? -1 : start + name.length(), true);
                }

                private void add(TreePath path, int start, int end, boolean declaring) {
                    if ((start < 0) || (end <= start) || !seen.add(((long) start << 32) | end)) {
                        return;
                    }
                    try {
                        var element = trees.getElement(path);
                        if (element != null) {
                            found.add(new NameUse(start, end, element, constructorOf(path), declaring));
                        }
                    } catch (RuntimeException _) {
                        // A tree javac could not attribute, in code too broken: no name here.
                    }
                }
            }.scan(unit, null);
            found.sort(Comparator.comparingInt(NameUse::start));
            return found;
        }

        /**
         * Where the name a declaration declares starts in its file, or where the declaration starts when the name is not
         * found.
         */
        int nameStart(CompilationUnitTree unit, Tree declaration, String name) {
            var start = wordIndex(lines(unit).text, name, nameSearchStart(declaration), (int) positions.getEndPosition(declaration));
            return (start >= 0) ? start : (int) Math.max(0, positions.getStartPosition(declaration));
        }

        /**
         * Where to look for a declaration's name: after its modifiers and annotations, and after a method's return type
         * or a variable's type, so a name among them is not taken for it.
         */
        private int nameSearchStart(Tree tree) {
            var from = positions.getStartPosition(tree);
            switch (tree) {
                case ClassTree type -> from = Math.max(from, positions.getEndPosition(type.getModifiers()));
                case MethodTree method -> {
                    from = Math.max(from, positions.getEndPosition(method.getModifiers()));
                    if (method.getReturnType() != null) {
                        from = Math.max(from, positions.getEndPosition(method.getReturnType()));
                    }
                    for (var parameter : method.getTypeParameters()) {
                        from = Math.max(from, positions.getEndPosition(parameter));
                    }
                }
                case VariableTree variable -> {
                    from = Math.max(from, positions.getEndPosition(variable.getModifiers()));
                    if (variable.getType() != null) {
                        from = Math.max(from, positions.getEndPosition(variable.getType()));
                    }
                }
                default -> {
                }
            }
            return (int) Math.max(0, from);
        }

        /**
         * The constructor a {@code new} calls, when the path is the class it names; null otherwise.
         */
        private Element constructorOf(TreePath path) {
            var parent = path.getParentPath();
            if (parent == null) {
                return null;
            }
            var leaf = path.getLeaf();
            if ((parent.getLeaf() instanceof ParameterizedTypeTree generic) && (generic.getType() == leaf)) {
                leaf = generic;
                parent = parent.getParentPath();
            }
            if ((parent != null) && (parent.getLeaf() instanceof NewClassTree created) && (created.getIdentifier() == leaf)) {
                return trees.getElement(parent);
            }
            return null;
        }

        /**
         * Puts where a type and what it declares are, as positions by {@link #positionKey}, for the signatures: its nested
         * types too, but nothing private, which no other file can use.
         */
        void positions(TypeElement type, Map<String, Pos> found) {
            put(type, found);
            for (var member : type.getEnclosedElements()) {
                if ((type.getKind() == ElementKind.RECORD) && (member.getKind() == ElementKind.FIELD)) {
                    put(member, found);
                } else if (member.getModifiers().contains(Modifier.PRIVATE)) {
                    continue;
                } else if (member instanceof TypeElement nested) {
                    positions(nested, found);
                } else {
                    put(member, found);
                }
            }
        }

        private void put(Element element, Map<String, Pos> found) {
            var key = positionKey(element);
            if ((key != null) && (declaration(element) instanceof Declaration.InSource(_, var pos, _))) {
                found.put(key, pos);
            }
        }

        /**
         * What tells a declaration from the others: {@link #key} for a type, method or constructor, the type's binary name
         * and the name for a field, an enum constant or a record component.
         */
        String positionKey(Element element) {
            if ((element instanceof TypeElement) || (element instanceof ExecutableElement)) {
                return key(element);
            }
            if (element.getEnclosingElement() instanceof TypeElement owner) {
                return elements.getBinaryName(owner) + "." + element.getSimpleName();
            }
            return null;
        }

        /**
         * Where an element is declared: in a source file javac read, at its name (at its class's, for a member javac made,
         * such as an enum's {@code valueOf}); in one of the project's files whose signatures javac read, where the
         * signatures say; or in a library's class files. Null for what has no declaration, such as a name javac could not
         * resolve, for which it makes a class of its own.
         */
        Declaration declaration(Element element) {
            var declared = declared(element);
            if ((declared == null) || (declared.getKind() == ElementKind.PACKAGE) || (declared.getKind() == ElementKind.MODULE)) {
                return null;
            }
            if ((declared instanceof TypeElement) && (declared.asType().getKind() == TypeKind.ERROR)) {
                return null;
            }
            var path = trees.getPath(declared);
            if ((path != null) && (path.getCompilationUnit() != null)) {
                var unit = path.getCompilationUnit();
                var file = pathOf(unit.getSourceFile());
                if (file != null) {
                    var name = (declared.getKind() == ElementKind.CONSTRUCTOR)
                        ? declared.getEnclosingElement().getSimpleName().toString()
                        : declared.getSimpleName().toString();
                    var leaf = path.getLeaf();
                    var start = wordIndex(lines(unit).text, name, nameSearchStart(leaf), (int) positions.getEndPosition(leaf));
                    var offset = (start >= 0) ? start : Math.max(0, positions.getStartPosition(leaf));
                    var accessor = (declared.getKind() == ElementKind.FIELD) && (element.getKind() == ElementKind.METHOD);
                    var described = accessor ? element : declared;
                    return new Declaration.InSource(file, lines(unit).pos(offset), describe(described));
                }
            }
            if (!isMember(declared)) {
                return null;
            }
            if ((declared.getEnclosingElement() instanceof TypeElement owner) &&
                (trees.getPath(owner) != null) &&
                (declaration(owner) instanceof Declaration.InSource(var file, var pos, _))) {
                return new Declaration.InSource(file, pos, describe(declared));
            }
            var top = declared;
            while ((top.getEnclosingElement() instanceof TypeElement outer)) {
                top = outer;
            }
            if (!(top instanceof TypeElement type)) {
                return null;
            }
            var inSignatures = inSignatures(type, declared);
            if (inSignatures != null) {
                return inSignatures;
            }
            var member = (top == declared) ? null : declared.getSimpleName().toString();
            return new Declaration.InLibrary(type.getQualifiedName().toString(), member, describe(declared));
        }

        /**
         * Where a declaration of a project class that javac read from the signatures is, in its source; null for a class
         * not read from there.
         */
        private Declaration inSignatures(TypeElement top, Element declared) {
            if (signatures == null) {
                return null;
            }
            var source = signatures.sourceOf(elements.getBinaryName(top).toString());
            var classFile = elements.getFileObjectOf(top);
            if ((source == null) || (classFile == null) || (classFile.getKind() != JavaFileObject.Kind.CLASS)) {
                return null;
            }
            var pos = signatures.position(source, positionKey(declared));
            var component = component(declared);
            if ((pos == null) && (component != null)) {
                pos = signatures.position(source, positionKey(component));
            }
            if (pos == null) {
                pos = signatures.position(source, positionKey(declared.getEnclosingElement()));
            }
            return new Declaration.InSource(source, (pos == null) ? new Pos(0, 0) : pos, describe(declared));
        }

        /**
         * What stands for an element in the source: a default constructor's class; for an implicit record accessor (or
         * one without a tree, which javac does not mark as implicit before it attributes the record), its component, or
         * the field javac makes of it when only the field has a tree, as before then; else the element itself.
         */
        private Element declared(Element element) {
            if (element == null) {
                return null;
            }
            var implicit = elements.getOrigin(element) != Elements.Origin.EXPLICIT;
            if (implicit && (element.getKind() == ElementKind.CONSTRUCTOR)) {
                return element.getEnclosingElement();
            }
            var component = component(element);
            if ((component == null) || (!implicit && (trees.getPath(element) != null))) {
                return element;
            }
            if (trees.getPath(component) != null) {
                return component;
            }
            for (var field : ElementFilter.fieldsIn(component.getEnclosingElement().getEnclosedElements())) {
                if (field.getSimpleName().equals(component.getSimpleName()) && (trees.getPath(field) != null)) {
                    return field;
                }
            }
            return element;
        }

        /**
         * The record component a method may be the accessor of, which a class file does not mark as implicit: the one
         * named as the method, when it is a record's and has no parameters. Null for any other element.
         */
        static RecordComponentElement component(Element element) {
            if (!(element instanceof ExecutableElement method) ||
                !method.getParameters().isEmpty() ||
                !(method.getEnclosingElement() instanceof TypeElement record) ||
                (record.getKind() != ElementKind.RECORD)) {
                return null;
            }
            for (var component : ElementFilter.recordComponentsIn(record.getEnclosedElements())) {
                if (component.getSimpleName().equals(method.getSimpleName())) {
                    return component;
                }
            }
            return null;
        }

        private static boolean isMember(Element element) {
            return switch (element.getKind()) {
                case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION_TYPE, METHOD, CONSTRUCTOR, FIELD, ENUM_CONSTANT -> true;
                default -> false;
            };
        }
    }

    /**
     * Where {@code word} last stands as a whole word between {@code from} and {@code to}: the name a member select or
     * reference ends with. -1 when it is not there.
     */
    private static int lastWord(CharSequence text, String word, int from, int to) {
        if ((from < 0) || (to < 0)) {
            return -1;
        }
        var found = -1;
        var index = wordIndex(text, word, from, to);
        while (index >= 0) {
            found = index;
            index = wordIndex(text, word, index + 1, to);
        }
        return found;
    }

    /**
     * A file's text, with where each line starts, to turn javac's offsets into positions.
     */
    static final class Lines {

        final String text;
        private final int[] starts;

        private Lines(String text, int[] starts) {
            this.text = text;
            this.starts = starts;
        }

        static Lines of(CharSequence content) {
            var text = content.toString();
            var starts = new ArrayList<Integer>();
            starts.add(0);
            for (var i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') {
                    starts.add(i + 1);
                }
            }
            return new Lines(text, starts.stream().mapToInt(Integer::intValue).toArray());
        }

        Pos pos(long offset) {
            var at = Math.clamp(offset, 0, text.length());
            var low = 0;
            var high = starts.length - 1;
            while (low < high) {
                var middle = (low + high + 1) >>> 1;
                if (starts[middle] <= at) {
                    low = middle;
                } else {
                    high = middle - 1;
                }
            }
            return new Pos(low, at - starts[low]);
        }

        int offset(Pos pos) {
            var line = Math.clamp(pos.line(), 0, starts.length - 1);
            return Math.min(text.length(), starts[line] + pos.column());
        }

        String line(int index) {
            var end = (index + 1 < starts.length) ? starts[index + 1] - 1 : text.length();
            return text.substring(starts[index], Math.max(starts[index], end)).stripTrailing();
        }
    }

    /**
     * A Java file's text as javac reads it: from the editor, or from disk for Find Usages. Identity class: javac tells
     * files apart by their objects, and the file manager fills in its binary name when it lists it.
     */
    private static final class SourceText extends SimpleJavaFileObject {

        private final Path path;
        private final String content;
        private String binaryName;

        SourceText(Path path, String content) {
            super(path.toUri(), Kind.SOURCE);
            this.path = path;
            this.content = content;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return content;
        }

        /**
         * Newer than any class file: of a class file and a source for the same class javac reads the newer, and this
         * text is the latest there is.
         */
        @Override
        public long getLastModified() {
            return Long.MAX_VALUE;
        }
    }

    /**
     * The file manager javac is given: the standard one, with the source roots' files that javac is also given as text
     * standing in for their copies on disk.
     */
    private static final class Sources extends ForwardingJavaFileManager<StandardJavaFileManager> {

        private final Map<Path, SourceText> sources;
        private final List<Path> roots;
        private final Set<Path> hidden;

        Sources(StandardJavaFileManager standard, Map<Path, SourceText> sources, List<Path> roots, Set<Path> hidden) {
            super(standard);
            this.sources = sources;
            this.roots = roots;
            this.hidden = hidden;
        }

        @Override
        public Iterable<JavaFileObject> list(Location location, String packageName, Set<JavaFileObject.Kind> kinds, boolean recurse)
            throws IOException {
            var listed = super.list(location, packageName, kinds, recurse);
            if ((location != StandardLocation.SOURCE_PATH) || (sources.isEmpty() && hidden.isEmpty())) {
                return listed;
            }
            var result = new ArrayList<JavaFileObject>();
            for (var file : listed) {
                if (!hidden.isEmpty() && hidden.contains(pathOf(file))) {
                    continue;
                }
                var source = sourceFor(file);
                if (source != null) {
                    source.binaryName = super.inferBinaryName(location, file);
                    result.add(source);
                } else {
                    result.add(file);
                }
            }
            return result;
        }

        @Override
        public String inferBinaryName(Location location, JavaFileObject file) {
            if (file instanceof SourceText source) {
                return (source.binaryName != null) ? source.binaryName : binaryName(source.path);
            }
            return super.inferBinaryName(location, file);
        }

        @Override
        public boolean isSameFile(FileObject a, FileObject b) {
            if ((a instanceof SourceText) || (b instanceof SourceText)) {
                return a.toUri().equals(b.toUri());
            }
            return super.isSameFile(a, b);
        }

        private SourceText sourceFor(JavaFileObject file) {
            var path = pathOf(file);
            return (path == null) ? null : sources.get(path);
        }

        private Path pathOf(JavaFileObject file) {
            try {
                return fileManager.asPath(file).toAbsolutePath().normalize();
            } catch (RuntimeException _) {
                return null;
            }
        }

        private String binaryName(Path path) {
            for (var root : roots) {
                if (path.startsWith(root)) {
                    var relative = root.relativize(path).toString();
                    return relative.substring(0, relative.length() - ".java".length()).replace(path.getFileSystem().getSeparator(), ".");
                }
            }
            var name = path.getFileName().toString();
            return name.substring(0, name.length() - ".java".length());
        }
    }
}
