package decaf4j.controllers;

import decaf4j.buildtools.BuildImporter;
import decaf4j.buildtools.BuildTool;
import decaf4j.buildtools.ImportCache;
import decaf4j.buildtools.Imported;
import decaf4j.buildtools.Jdk;
import decaf4j.buildtools.ProjectLibraries;
import decaf4j.models.CacheFolder;
import decaf4j.models.Library;
import decaf4j.models.ProjectSettings;
import decaf4j.models.Work;
import decaf4j.navigation.LibraryIndex;
import decaf4j.process.CpuUse;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;

/**
 * The project's Maven, Gradle or sbt build and the libraries it uses, with those the user added in the project's settings
 * and the JDK's sources. Opening a project with a build shows the libraries
 * of its last import at once; it is imported again when a build file has changed since, and the first time only once
 * the user agrees, because importing runs the build. Imports run one at a time on a virtual thread, and the window
 * hears about them on the event dispatch thread.
 *
 * <p>The {@code decaf4j.importBuilds} system property can answer the question for the user: {@code always} or
 * {@code never} (tests use it); the default, {@code ask}, asks.
 */
public final class BuildController {

    private static final long PROGRESS_MILLIS = 150;

    /**
     * What the controller tells the window. All calls arrive on the event dispatch thread.
     */
    public interface View {

        /**
         * The libraries or the state of their import changed; {@code tool} is null when the project has no build.
         */
        void librariesChanged(BuildTool tool, LibraryIndex libraries, State state);

        /**
         * Asks whether to import a build the user has not imported before, which runs it.
         */
        boolean confirmImport(BuildTool tool, Path root);

        void showMessage(String text);

        void showError(String title, String message);
    }

    /**
     * Where the import of the open project's build stands. The libraries of the last import stay listed while the build
     * is imported again, and when that fails.
     */
    public enum State {
        NOT_IMPORTED("not imported"),
        IMPORTING("importing…"),
        FAILED("import failed"),
        IMPORTED(null);

        private final String label;

        State(String label) {
            this.label = label;
        }

        /**
         * A few words for the libraries' heading, or null once the libraries are imported.
         */
        public String label() {
            return label;
        }
    }

    private final View view;
    private final ImportCache cache;
    private final Path extractRoot;
    private final Map<String, String> environment;
    private final ProjectLibraries projectLibraries;
    /**
     * Whom the imports are done for, in the Activity Monitor: the project opened.
     */
    private final CpuUse.Owner cpu = new CpuUse.Owner("");

    /**
     * Imports and reads the libraries one job at a time, on a platform thread, so the Activity Monitor counts its CPU
     * (indexing the libraries' jars) with that of the build tool it runs.
     */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
        CpuUse.threads("build-import", new CpuUse.Use(Work.BUILD_IMPORT.key(), cpu))
    );

    /**
     * Whether the build is imported again on its own when its files change (Build import, a kind of background work).
     */
    private volatile boolean automatic = true;
    private final Activities activities = new Activities();
    private final AtomicInteger generation = new AtomicInteger();
    private volatile LibraryIndex libraries = LibraryIndex.empty();
    private volatile Library jdk;
    private volatile ProjectSettings settings = ProjectSettings.DEFAULT;
    private volatile List<Library> imported = List.of();
    private volatile ProjectLibraries.Resolved custom = ProjectLibraries.Resolved.NONE;
    private volatile State state = State.NOT_IMPORTED;
    private volatile Path root;
    private volatile BuildTool tool;
    private volatile boolean trusted;
    private volatile long lastProgress;

    public BuildController(View view) {
        this(view, ImportCache.standard(), CacheFolder.of("library-sources"), Map.of());
    }

    /**
     * A controller keeping its imports in {@code cache}, copying opened library files to {@code extractRoot}, and
     * running the build tools with {@code environment} added to theirs.
     */
    public BuildController(View view, ImportCache cache, Path extractRoot, Map<String, String> environment) {
        this(view, cache, extractRoot, environment, ProjectLibraries.standard(environment));
    }

    /**
     * A controller as above that resolves the libraries the user adds to a project with {@code projectLibraries}.
     */
    public BuildController(View view,
                           ImportCache cache,
                           Path extractRoot,
                           Map<String, String> environment,
                           ProjectLibraries projectLibraries) {
        this.view = view;
        this.cache = cache;
        this.extractRoot = extractRoot;
        this.environment = Map.copyOf(environment);
        this.projectLibraries = projectLibraries;
        this.jdk = jdkLibrary(ProjectSettings.DEFAULT);
    }

    /**
     * The JDK's sources as a library, indexed with every project so Ctrl+click reaches {@code Long} or {@code List}:
     * the project's runtime JDK's when it has them, else those of the JDK {@link Jdk#forSources} finds; null when no JDK
     * at hand has them.
     */
    private Library jdkLibrary(ProjectSettings project) {
        Jdk found = null;
        try {
            var chosen = Jdk.chosen(project.jdkHome(), project.jdkVersion(), () -> Jdk.installed(environment));
            if ((chosen != null) && (chosen.sources() != null)) {
                found = chosen;
            }
        } catch (IOException _) {
            // A run says that the project's JDK is missing; its sources are only looked for here.
        }
        if (found == null) {
            found = Jdk.forSources(environment);
        }
        if (found == null) {
            return null;
        }
        var sources = found.sources();
        return new Library("jdk", "jdk", found.version(), null, Library.Scope.COMPILE, sources, sources);
    }

    /**
     * The libraries of the last import, for navigation and the project tree.
     */
    public LibraryIndex libraries() {
        return libraries;
    }

    /**
     * The libraries the last import found, without those the user added.
     */
    public List<Library> importedLibraries() {
        return imported;
    }

    /**
     * The libraries the user added to the project in its settings, with their jars, as far as they are resolved.
     */
    public List<Library> customLibraries() {
        return custom.libraries();
    }

    /**
     * The jars of the libraries the user added, for the classpath of files run as they are.
     */
    public List<Path> customClasspath() {
        return custom.libraries().stream().map(Library::jar).toList();
    }

    /**
     * The project's build tool, or null when it has no build.
     */
    public BuildTool tool() {
        return tool;
    }

    /**
     * Looks for a build in a project folder that was just opened, and imports it after asking the first time; with
     * {@code agreed}, the user already asked for the import, so it is not asked again. The libraries the project's
     * settings add are listed with the build's, resolved first if they were not before. Call on the event dispatch
     * thread.
     */
    public void open(Path folder, boolean agreed, ProjectSettings projectSettings) {
        var current = generation.incrementAndGet();
        root = folder;
        cpu.rename(String.valueOf(folder.getFileName()));
        tool = BuildTool.of(folder);
        trusted = false;
        settings = projectSettings;
        imported = List.of();
        custom = ProjectLibraries.Resolved.NONE;
        publish(tool, LibraryIndex.empty(), State.NOT_IMPORTED);
        var opened = tool;
        worker.execute(activities.during("Reading the project's libraries", () -> {
            jdk = jdkLibrary(projectSettings);
            var known = projectLibraries.known(folder, projectSettings);
            custom = (known == null) ? ProjectLibraries.Resolved.NONE : known;
            if (known == null) {
                worker.execute(() -> resolveProjectLibraries(current, folder, projectSettings));
            }
            if (opened == null) {
                var jdkOnly = index(List.of());
                SwingUtilities.invokeLater(() -> {
                    if (generation.get() == current) {
                        publish(null, jdkOnly, State.IMPORTED);
                    }
                });
                return;
            }
            var entry = cache.load(folder);
            var fingerprint = fingerprint(folder);
            if ((entry == null) || (entry.imported().tool() != opened)) {
                var jdkOnly = index(List.of());
                SwingUtilities.invokeLater(() -> {
                    if (generation.get() == current) {
                        publish(opened, jdkOnly, State.NOT_IMPORTED);
                        firstImport(current, folder, opened, agreed);
                    }
                });
                return;
            }
            trusted = true;
            var index = index(entry.imported().libraries());
            SwingUtilities.invokeLater(() -> {
                if (generation.get() != current) {
                    return;
                }
                publish(opened, index, State.IMPORTED);
                if (agreed) {
                    importNow();
                } else if (!fingerprint.equals(entry.fingerprint()) && automatic) {
                    view.showMessage(opened.label() + " build files changed since the last import");
                    importNow();
                } else if (!fingerprint.equals(entry.fingerprint())) {
                    view.showMessage(opened.label() + " build files changed since the last import: Build › Reload imports them");
                }
            });
        }));
    }

    /**
     * Imports the build again on its own when its files change, or stops doing so; off, only {@link #reload} imports it.
     */
    public void importAutomatically(boolean on) {
        automatic = on;
    }

    /**
     * The work running in the background that the user may be waiting on.
     */
    public Activities activities() {
        return activities;
    }

    /**
     * Imports the open project's build now, as the Build menu asks; a build the user asks for counts as trusted. Says
     * why when there is no project or it has no build.
     */
    public void reload() {
        var folder = root;
        if (folder == null) {
            view.showError("No Build to Import", "No project is open. Use Build › Import Maven, Gradle or sbt Project… to open one.");
            return;
        }
        tool = BuildTool.of(folder);
        if (tool == null) {
            view.showError(
                "No Build to Import",
                "The project has no Maven, Gradle or sbt build: no pom.xml, build.gradle, settings.gradle or build.sbt."
            );
            return;
        }
        trusted = true;
        importNow();
    }

    /**
     * Imports the build again after one of its files was saved, if the user has imported it before and imports are
     * automatic.
     */
    public void fileSaved(Path file) {
        var folder = root;
        if (automatic && trusted && (folder != null) && (tool != null) && file.startsWith(folder) && BuildTool.isBuildFile(file)) {
            importNow();
        }
    }

    /**
     * Takes the open project's new settings: lists the JDK's sources and the libraries the user added as they now are,
     * resolving those Maven did not resolve before, without importing the build again. Call on the event dispatch
     * thread.
     */
    public void settingsChanged(ProjectSettings changed) {
        var folder = root;
        settings = changed;
        if (folder == null) {
            return;
        }
        var current = generation.get();
        worker.execute(() -> {
            jdk = jdkLibrary(changed);
            resolveProjectLibraries(current, folder, changed);
        });
    }

    /**
     * Resolves the libraries the project's settings add, running Maven when it did not resolve them before, and lists
     * them with the build's. Runs on the worker.
     */
    private void resolveProjectLibraries(int current, Path folder, ProjectSettings project) {
        var resolved = projectLibraries.known(folder, project);
        if (resolved == null) {
            SwingUtilities.invokeLater(() -> {
                if (generation.get() == current) {
                    view.showMessage("Resolving the project's libraries with Maven…");
                }
            });
            try (var _ = activities.start("Resolving the project's libraries with Maven")) {
                resolved = projectLibraries.resolve(folder, project, line -> progress(current, "Maven", line));
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> {
                    if (generation.get() == current) {
                        view.showMessage("The project's libraries could not be resolved");
                        view.showError("Project Libraries", e.getMessage());
                    }
                });
                // The jar files still count.
                var jarsOnly = project.withLibraries(new ArrayList<ProjectSettings.ProjectLibrary>(project.jarLibraries()));
                resolved = projectLibraries.known(folder, jarsOnly);
            }
        }
        if (generation.get() != current) {
            return;
        }
        custom = (resolved == null) ? ProjectLibraries.Resolved.NONE : resolved;
        var index = index(imported);
        var problems = custom.problems();
        var count = custom.libraries().size();
        SwingUtilities.invokeLater(() -> {
            if (generation.get() != current) {
                return;
            }
            publish(tool, index, state);
            view.showMessage("The project's libraries: " + count + ((count == 1) ? " jar" : " jars"));
            if (!problems.isEmpty()) {
                view.showError("Project Libraries", String.join("\n", problems.stream().limit(20).toList()));
            }
        });
    }

    /**
     * The libraries to list: the build's, those the user added, and the JDK's sources.
     */
    private LibraryIndex index(List<Library> fromBuild) {
        imported = List.copyOf(fromBuild);
        var all = new ArrayList<Library>(fromBuild);
        all.addAll(custom.libraries());
        return LibraryIndex.build(all, jdk, extractRoot);
    }

    public void close() {
        generation.incrementAndGet();
        worker.shutdownNow();
    }

    private void firstImport(int current, Path folder, BuildTool found, boolean asked) {
        if (generation.get() != current) {
            return;
        }
        var policy = asked ? "always" : System.getProperty("decaf4j.importBuilds", "ask");
        var agreed = switch (policy) {
            case "always" -> true;
            case "never" -> false;
            default -> view.confirmImport(found, folder);
        };
        if (agreed) {
            trusted = true;
            importNow();
        } else {
            view.showMessage(found.label() + " build not imported: Build › Reload Maven/Gradle/sbt Build imports it");
        }
    }

    private void importNow() {
        var current = generation.get();
        var folder = root;
        var importing = tool;
        view.showMessage("Importing the " + importing.label() + " build…");
        publish(importing, libraries, State.IMPORTING);
        worker.execute(() -> {
            try (var _ = activities.start("Importing the " + importing.label() + " build")) {
                // Taken before the build runs, so an edit made while it runs is seen next time.
                var fingerprint = fingerprint(folder);
                var imported = BuildImporter.of(importing, environment).importProject(folder, line -> progress(current, importing, line));
                cache.save(folder, new ImportCache.Entry(imported, fingerprint));
                var index = index(imported.libraries());
                SwingUtilities.invokeLater(() -> imported(current, importing, imported, index));
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> {
                    if (generation.get() == current) {
                        publish(importing, libraries, State.FAILED);
                        view.showMessage(importing.label() + " import failed");
                        view.showError(importing.label() + " Import Failed", e.getMessage());
                    }
                });
            }
        });
    }

    private void imported(int current, BuildTool importing, Imported imported, LibraryIndex index) {
        if (generation.get() != current) {
            return;
        }
        publish(importing, index, State.IMPORTED);
        var withSources = imported.libraries().stream().filter(library -> library.hasSources()).count();
        view.showMessage(
            "Imported the %s build: %d libraries, %d with sources".formatted(importing.label(), imported.libraries().size(), withSources)
        );
        if (!imported.problems().isEmpty()) {
            view.showError(
                importing.label() + " Import Problems",
                "Some libraries could not be resolved:\n" + String.join("\n", imported.problems().stream().limit(20).toList())
            );
        }
    }

    private void publish(BuildTool importing, LibraryIndex index, State newState) {
        libraries = index;
        state = newState;
        view.librariesChanged(importing, index, newState);
    }

    /**
     * Shows the build tool's output in the status bar, a few times a second at most.
     */
    private void progress(int current, BuildTool importing, String line) {
        progress(current, importing.label(), line);
    }

    private void progress(int current, String tool, String line) {
        var now = System.currentTimeMillis();
        if (now - lastProgress < PROGRESS_MILLIS) {
            return;
        }
        lastProgress = now;
        var text = tool + ": " + line.strip();
        SwingUtilities.invokeLater(() -> {
            if (generation.get() == current) {
                view.showMessage(text);
            }
        });
    }

    private static String fingerprint(Path folder) {
        try {
            return ImportCache.fingerprint(folder);
        } catch (IOException _) {
            return "";
        }
    }
}
