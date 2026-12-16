package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonValue;

/**
 * A project's own settings, kept in {@code .decaf4j/project.json}:
 *
 * <pre>
 * {
 *   "version": 1,
 *   "jdk": {
 *     "home": "/usr/lib/jvm/temurin-25",
 *     "version": "25.0.1"
 *   },
 *   "languageLevel": "25-preview",
 *   "libraries": [
 *     {"maven": "com.google.guava:guava:33.4.0-jre"},
 *     {"maven": "org.slf4j:slf4j-api:2.0.16", "transitive": false},
 *     {"jar": "lib/tool.jar", "sources": "lib/tool-sources.jar"}
 *   ],
 *   "inspections": {
 *     "missingBraces": true,
 *     "unusedImport": false
 *   },
 *   "background": {
 *     "gitStatus": false,
 *     "javaAnalysis": true
 *   }
 * }
 * </pre>
 *
 * {@code jdk} is the project's runtime JDK, by its home and its version, so that on another machine a JDK of the same
 * version can stand in for it; without one, programs run on {@code JAVA_HOME}'s JDK, or decaf4j's.
 * {@code languageLevel} is the Java release Java files are compiled for when run as they are, with {@code -preview}
 * when preview features are on; without one it is the JDK's. {@code libraries} are libraries the user added: Maven
 * artifacts by their coordinates, resolved with their dependencies unless {@code transitive} is false, and jar files,
 * by paths relative to the project folder when they are inside it. {@code inspections} turns inspections (the analysis
 * layer's {@code Inspection}s, by their ids) on or off for the project; those it leaves out are as they are by default.
 * {@code background} turns kinds of background work ({@link Work}) on or off for the project, by their keys, whatever
 * the IDE's settings say; those it leaves out are as the IDE's settings have them.
 */
public value record ProjectSettings(String jdkHome,
                                    String jdkVersion,
                                    LanguageLevel languageLevel,
                                    List<ProjectLibrary> libraries,
                                    Map<String, Boolean> inspections,
                                    Map<Work, Boolean> work) {

    public static final int VERSION = 1;

    public static final String FILE = "project.json";

    public static final ProjectSettings DEFAULT = new ProjectSettings("", "", LanguageLevel.JDK_DEFAULT, List.of(), Map.of(), Map.of());

    private static final Set<String> OWNED = Set.of("version", "jdk", "languageLevel", "libraries", "inspections", "background");

    /**
     * The Java release that code is compiled for. {@link #JDK_DEFAULT} is the JDK's own release; preview features can
     * be on only for a JDK's own release, as javac allows them for no other.
     */
    public value record LanguageLevel(int release, boolean preview) {

        public static final LanguageLevel JDK_DEFAULT = new LanguageLevel(0, false);

        private static final Pattern TEXT = Pattern.compile("(\\d{1,3})(-preview)?");

        public LanguageLevel {
            if (release <= 0) {
                release = 0;
                preview = false;
            }
        }

        public boolean isJdkDefault() {
            return release == 0;
        }

        /**
         * The level as the file holds it: {@code 21}, {@code 25-preview}; empty for the JDK's default.
         */
        public String text() {
            if (isJdkDefault()) {
                return "";
            }
            return preview ? release + "-preview" : Integer.toString(release);
        }

        /**
         * The level as people read it: {@code 21}, {@code 25 (preview features)}, {@code JDK default}.
         */
        public String label() {
            if (isJdkDefault()) {
                return "JDK default";
            }
            return preview ? release + " (preview features)" : Integer.toString(release);
        }

        /**
         * The level a file's text stands for; the JDK's default for empty text or text that is not a level.
         */
        public static LanguageLevel parse(String text) {
            var matcher = TEXT.matcher((text == null) ? "" : text.strip());
            if (!matcher.matches()) {
                return JDK_DEFAULT;
            }
            return new LanguageLevel(Integer.parseInt(matcher.group(1)), matcher.group(2) != null);
        }
    }

    /**
     * A library the user added to the project.
     */
    public sealed interface ProjectLibrary {

        /**
         * How the library is named to the user.
         */
        String label();
    }

    /**
     * A Maven artifact, by its coordinates {@code group:artifact:version}, with a classifier after them when it has
     * one; Maven resolves it, and its dependencies too when {@code transitive}, into its local repository.
     */
    public value record MavenLibrary(String coordinates, boolean transitive) implements ProjectLibrary {

        private static final Pattern PART = Pattern.compile("[A-Za-z0-9_.+-]+");

        public MavenLibrary {
            coordinates = coordinates.strip();
        }

        @Override
        public String label() {
            return transitive ? coordinates : coordinates + " (without dependencies)";
        }

        /**
         * The coordinates' parts: group, artifact, version and, when there is one, classifier.
         */
        public List<String> parts() {
            return List.of(coordinates.split(":", -1));
        }

        /**
         * Why coordinates cannot name a Maven artifact, or null when they can: they need a group, an artifact and a
         * version, and may have a classifier, separated by colons, each of letters, digits and {@code _ . + -}.
         * Version ranges are not taken, so that what is resolved stays the same.
         */
        public static String problem(String coordinates) {
            var text = coordinates.strip();
            if (text.isEmpty()) {
                return "Enter the library's Maven coordinates, as group:artifact:version";
            }
            var parts = text.split(":", -1);
            if ((parts.length < 3) || (parts.length > 4)) {
                return "\"" + text + "\" is not group:artifact:version (or group:artifact:version:classifier)";
            }
            for (var part : parts) {
                if (!PART.matcher(part).matches()) {
                    return "\"" + text + "\" has an empty part, or characters Maven coordinates do not have";
                }
            }
            return null;
        }
    }

    /**
     * A jar file, by its path, relative to the project folder when it is inside it, and its sources jar, or empty.
     */
    public value record JarLibrary(String path, String sources) implements ProjectLibrary {

        public JarLibrary {
            sources = (sources == null) ? "" : sources;
        }

        @Override
        public String label() {
            return path;
        }

        public Path resolve(Path project) {
            return project.resolve(path).toAbsolutePath().normalize();
        }

        /**
         * The sources jar's path, or null when there is none.
         */
        public Path resolveSources(Path project) {
            return sources.isEmpty() ? null : project.resolve(sources).toAbsolutePath().normalize();
        }

        /**
         * A jar named by its path, kept relative to the project folder when it is inside it.
         */
        public static JarLibrary of(Path project, Path jar, Path sourcesJar) {
            return new JarLibrary(relative(project, jar), (sourcesJar == null) ? "" : relative(project, sourcesJar));
        }

        private static String relative(Path project, Path file) {
            var root = project.toAbsolutePath().normalize();
            var path = file.toAbsolutePath().normalize();
            return path.startsWith(root) ? root.relativize(path).toString().replace('\\', '/') : path.toString();
        }
    }

    public ProjectSettings {
        jdkHome = (jdkHome == null) ? "" : jdkHome.strip();
        jdkVersion = (jdkVersion == null) ? "" : jdkVersion.strip();
        if (jdkHome.isEmpty()) {
            jdkVersion = "";
        }
        languageLevel = (languageLevel == null) ? LanguageLevel.JDK_DEFAULT : languageLevel;
        libraries = List.copyOf(libraries);
        inspections = Collections.unmodifiableMap(new TreeMap<>(inspections));
        var chosen = new EnumMap<Work, Boolean>(Work.class);
        for (var entry : work.entrySet()) {
            if (entry.getKey().switchable()) {
                chosen.put(entry.getKey(), entry.getValue());
            }
        }
        work = Collections.unmodifiableMap(chosen);
    }

    /**
     * Settings without inspections or background work turned on or off.
     */
    public ProjectSettings(String jdkHome, String jdkVersion, LanguageLevel languageLevel, List<ProjectLibrary> libraries) {
        this(jdkHome, jdkVersion, languageLevel, libraries, Map.of(), Map.of());
    }

    /**
     * Settings without background work turned on or off.
     */
    public ProjectSettings(String jdkHome,
                           String jdkVersion,
                           LanguageLevel languageLevel,
                           List<ProjectLibrary> libraries,
                           Map<String, Boolean> inspections) {
        this(jdkHome, jdkVersion, languageLevel, libraries, inspections, Map.of());
    }

    public static Path location(Path project) {
        return ProjectFolder.file(project, FILE);
    }

    /**
     * The settings kept for a project, or the defaults when it has none. Throws, saying where, when the file cannot be
     * read or is not JSON.
     */
    public static ProjectSettings load(Path project) throws IOException {
        var file = location(project);
        if (!Files.isRegularFile(file)) {
            return DEFAULT;
        }
        return fromJson(JsonData.read(file));
    }

    /**
     * Keeps the settings in the project's {@code .decaf4j} folder, which is created when missing.
     */
    public void save(Path project) throws IOException {
        ProjectFolder.create(project);
        JsonData.write(location(project), toJson(), OWNED);
    }

    public boolean hasJdk() {
        return !jdkHome.isEmpty();
    }

    public ProjectSettings withJdk(String home, String version) {
        return new ProjectSettings(home, version, languageLevel, libraries, inspections, work);
    }

    public ProjectSettings withLanguageLevel(LanguageLevel level) {
        return new ProjectSettings(jdkHome, jdkVersion, level, libraries, inspections, work);
    }

    public ProjectSettings withLibraries(List<ProjectLibrary> newLibraries) {
        return new ProjectSettings(jdkHome, jdkVersion, languageLevel, newLibraries, inspections, work);
    }

    /**
     * The same settings turning the inspections on or off as {@code chosen} says, by their ids.
     */
    public ProjectSettings withInspections(Map<String, Boolean> chosen) {
        return new ProjectSettings(jdkHome, jdkVersion, languageLevel, libraries, chosen, work);
    }

    /**
     * The same settings turning a kind of background work on or off for the project, or, for null, leaving it as the
     * IDE's settings have it.
     */
    public ProjectSettings withWork(Work kind, Boolean on) {
        var chosen = new EnumMap<Work, Boolean>(Work.class);
        chosen.putAll(work);
        if (on == null) {
            chosen.remove(kind);
        } else {
            chosen.put(kind, on);
        }
        return new ProjectSettings(jdkHome, jdkVersion, languageLevel, libraries, inspections, chosen);
    }

    /**
     * Whether a kind of background work runs in the project: as these settings say, else as the IDE's do.
     */
    public boolean runs(Work kind, IdeSettings ide) {
        var on = work.get(kind);
        return (on == null) ? ide.runs(kind) : on;
    }

    /**
     * The Maven artifacts among the libraries.
     */
    public List<MavenLibrary> mavenLibraries() {
        var found = new ArrayList<MavenLibrary>();
        for (var library : libraries) {
            if (library instanceof MavenLibrary maven) {
                found.add(maven);
            }
        }
        return found;
    }

    /**
     * The jar files among the libraries.
     */
    public List<JarLibrary> jarLibraries() {
        var found = new ArrayList<JarLibrary>();
        for (var library : libraries) {
            if (library instanceof JarLibrary jar) {
                found.add(jar);
            }
        }
        return found;
    }

    /**
     * The settings as JSON, leaving out those at their defaults.
     */
    public JsonObject toJson() {
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("version", JsonNumber.of(VERSION));
        if (hasJdk()) {
            var jdk = new LinkedHashMap<String, JsonValue>();
            jdk.put("home", JsonData.text(jdkHome));
            jdk.put("version", JsonData.text(jdkVersion));
            members.put("jdk", JsonData.object(jdk));
        }
        members.put("languageLevel", JsonData.text(languageLevel.text()));
        if (!libraries.isEmpty()) {
            var items = new ArrayList<JsonValue>();
            for (var library : libraries) {
                var item = new LinkedHashMap<String, JsonValue>();
                switch (library) {
                    case MavenLibrary(var coordinates, var transitive) -> {
                        item.put("maven", JsonData.text(coordinates));
                        if (!transitive) {
                            item.put("transitive", JsonBoolean.of(false));
                        }
                    }
                    case JarLibrary(var path, var sources) -> {
                        item.put("jar", JsonData.text(path));
                        item.put("sources", JsonData.text(sources));
                    }
                }
                items.add(JsonData.object(item));
            }
            members.put("libraries", JsonArray.of(items));
        }
        if (!inspections.isEmpty()) {
            var chosen = new LinkedHashMap<String, JsonValue>();
            for (var entry : inspections.entrySet()) {
                chosen.put(entry.getKey(), JsonBoolean.of(entry.getValue()));
            }
            members.put("inspections", JsonData.object(chosen));
        }
        if (!work.isEmpty()) {
            var chosen = new LinkedHashMap<String, JsonValue>();
            for (var entry : work.entrySet()) {
                chosen.put(entry.getKey().key(), JsonBoolean.of(entry.getValue()));
            }
            members.put("background", JsonData.object(chosen));
        }
        return JsonData.object(members);
    }

    /**
     * Settings as a file holds them, each one missing or of another kind read as its default. A library that is
     * neither a Maven artifact nor a jar is left out, and so is an inspection or a kind of background work that is not
     * turned on or off.
     */
    public static ProjectSettings fromJson(JsonValue json) {
        var jdk = JsonData.member(json, "jdk");
        var libraries = new ArrayList<ProjectLibrary>();
        for (var item : JsonData.list(json, "libraries")) {
            var maven = JsonData.string(item, "maven", "");
            var jar = JsonData.string(item, "jar", "");
            if (!maven.isBlank()) {
                libraries.add(new MavenLibrary(maven, JsonData.bool(item, "transitive", true)));
            } else if (!jar.isBlank()) {
                libraries.add(new JarLibrary(jar, JsonData.string(item, "sources", "")));
            }
        }
        var inspections = new LinkedHashMap<String, Boolean>();
        for (var entry : JsonData.members(json, "inspections").entrySet()) {
            if (entry.getValue() instanceof JsonBoolean on) {
                inspections.put(entry.getKey(), on.asBoolean());
            }
        }
        var work = new EnumMap<Work, Boolean>(Work.class);
        for (var entry : JsonData.members(json, "background").entrySet()) {
            var kind = Work.byKey(entry.getKey());
            if ((kind != null) && (entry.getValue() instanceof JsonBoolean on)) {
                work.put(kind, on.asBoolean());
            }
        }
        return new ProjectSettings(
            JsonData.string(jdk, "home", ""),
            JsonData.string(jdk, "version", ""),
            LanguageLevel.parse(JsonData.string(json, "languageLevel", "")),
            libraries,
            inspections,
            work
        );
    }
}
