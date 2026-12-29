package decaf4j.buildtools;

import com.google.common.escape.Escaper;
import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import com.google.common.xml.XmlEscapers;
import decaf4j.models.CacheFolder;
import decaf4j.models.JsonData;
import decaf4j.models.Library;
import decaf4j.models.ProjectSettings;
import decaf4j.models.ProjectSettings.MavenLibrary;
import decaf4j.process.Processes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The libraries a user added to a project in its settings, as libraries with jars: jar files as they are, and Maven
 * artifacts resolved by Maven itself. For those, decaf4j writes a pom that depends on them in a scratch folder of its
 * cache and runs {@code mvn} on it with the pinned maven-dependency-plugin, as an import does, so they and their
 * sources jars are downloaded into Maven's local repository ({@code ~/.m2/repository} unless the user's Maven
 * settings move it) through the user's repositories, mirrors and credentials.
 *
 * <p>Maven runs from {@code DECAF4J_MVN}, else the PATH, never from a wrapper in the project: the libraries may come
 * from a project file someone else wrote, and resolving them should not run the project's code.
 *
 * <p>What was resolved is remembered in the cache, by the artifacts asked for, so Maven runs again only when they
 * change or a jar has gone from the local repository.
 */
public final class ProjectLibraries {

    private static final Escaper XML = XmlEscapers.xmlContentEscaper();

    private static final int VERSION = 1;

    /**
     * Libraries with their jars, and what could not be found.
     */
    public value record Resolved(List<Library> libraries, List<String> problems) {

        public static final Resolved NONE = new Resolved(List.of(), List.of());

        public Resolved {
            libraries = List.copyOf(libraries);
            problems = List.copyOf(problems);
        }
    }

    private final Path cache;
    private final Map<String, String> environment;

    /**
     * Resolves into {@code cache}, running Maven with {@code environment} added to its own.
     */
    public ProjectLibraries(Path cache, Map<String, String> environment) {
        this.cache = cache;
        this.environment = Map.copyOf(environment);
    }

    public static ProjectLibraries standard(Map<String, String> environment) {
        return new ProjectLibraries(CacheFolder.of("project-libraries"), environment);
    }

    /**
     * The libraries as far as they are known without running Maven: the jar files, and the Maven artifacts as last
     * resolved; null when the artifacts were not resolved yet, or a jar of theirs has gone.
     */
    public Resolved known(Path project, ProjectSettings settings) {
        var maven = remembered(settings.mavenLibraries());
        if (maven == null) {
            return null;
        }
        return join(jars(project, settings), maven);
    }

    /**
     * The libraries with their jars, running Maven when the artifacts were not resolved before; {@code progress} gets
     * Maven's output. Throws when Maven cannot run or resolves nothing; artifacts it could not resolve beside others
     * that it could are reported in the result.
     */
    public Resolved resolve(Path project, ProjectSettings settings, Consumer<String> progress) throws IOException {
        return join(jars(project, settings), resolve(settings.mavenLibraries(), progress));
    }

    /**
     * Maven artifacts with their jars, as {@link #resolve(Path, ProjectSettings, Consumer)} finds a project's.
     */
    public Resolved resolve(List<MavenLibrary> artifacts, Consumer<String> progress) throws IOException {
        var maven = remembered(artifacts);
        if (maven == null) {
            maven = runMaven(artifacts, progress);
            remember(artifacts, maven);
        }
        return maven;
    }

    private static Resolved join(Resolved first, Resolved second) {
        var libraries = new ArrayList<Library>(first.libraries());
        libraries.addAll(second.libraries());
        var problems = new ArrayList<String>(first.problems());
        problems.addAll(second.problems());
        return new Resolved(libraries, problems);
    }

    private static Resolved jars(Path project, ProjectSettings settings) {
        var libraries = new ArrayList<Library>();
        var problems = new ArrayList<String>();
        for (var jar : settings.jarLibraries()) {
            var file = jar.resolve(project);
            if (!Files.isRegularFile(file)) {
                problems.add("No such jar: " + file);
                continue;
            }
            var sources = jar.resolveSources(project);
            libraries.add(Library.file(file, ((sources != null) && Files.isRegularFile(sources)) ? sources : null));
        }
        return new Resolved(libraries, problems);
    }

    /**
     * The artifacts as last resolved, or null when they were not, or a jar has gone since.
     */
    private Resolved remembered(List<MavenLibrary> wanted) {
        if (wanted.isEmpty()) {
            return Resolved.NONE;
        }
        var file = cacheFile(wanted);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            var json = JsonData.read(file);
            if (!requests(wanted).equals(strings(json, "request"))) {
                return null;
            }
            var libraries = new ArrayList<Library>();
            for (var item : JsonData.list(json, "libraries")) {
                var jar = Path.of(JsonData.string(item, "jar", ""));
                if (!Files.isRegularFile(jar)) {
                    return null;
                }
                var sources = JsonData.string(item, "sources", "");
                var classifier = JsonData.string(item, "classifier", "");
                var library = new Library(
                    JsonData.string(item, "group", ""),
                    JsonData.string(item, "artifact", ""),
                    JsonData.string(item, "version", ""),
                    classifier.isEmpty() ? null : classifier,
                    Library.Scope.COMPILE,
                    jar,
                    sources.isEmpty() ? null : Path.of(sources)
                );
                libraries.add(library);
            }
            return new Resolved(libraries, strings(json, "problems"));
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    private static List<String> strings(JsonValue json, String name) {
        var found = new ArrayList<String>();
        for (var item : JsonData.list(json, name)) {
            if (item instanceof JsonString text) {
                found.add(text.asString());
            }
        }
        return found;
    }

    private void remember(List<MavenLibrary> wanted, Resolved resolved) throws IOException {
        if (wanted.isEmpty()) {
            return;
        }
        var items = new ArrayList<JsonValue>();
        for (var library : resolved.libraries()) {
            var members = new LinkedHashMap<String, JsonValue>();
            members.put("group", JsonData.text(library.group()));
            members.put("artifact", JsonData.text(library.artifact()));
            members.put("version", JsonData.text(library.version()));
            members.put("classifier", JsonData.text(library.classifier()));
            members.put("jar", JsonData.text(library.jar().toString()));
            members.put("sources", library.hasSources() ? JsonString.of(library.sources().toString()) : null);
            items.add(JsonData.object(members));
        }
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("version", JsonNumber.of(VERSION));
        members.put("request", JsonArray.of(requests(wanted).stream().map(JsonString::of).toList()));
        members.put("libraries", JsonArray.of(items));
        members.put("problems", JsonArray.of(resolved.problems().stream().map(JsonString::of).toList()));
        JsonData.write(cacheFile(wanted), JsonData.object(members));
    }

    /**
     * Runs Maven on a pom that depends on the artifacts, and reads what it resolved.
     */
    private Resolved runMaven(List<MavenLibrary> wanted, Consumer<String> progress) throws IOException {
        if (wanted.isEmpty()) {
            return Resolved.NONE;
        }
        for (var library : wanted) {
            var problem = MavenLibrary.problem(library.coordinates());
            if (problem != null) {
                throw new IOException(problem);
            }
        }
        Files.createDirectories(cache);
        var scratch = Files.createTempDirectory(cache, "resolve");
        try {
            var pom = Files.writeString(scratch.resolve("pom.xml"), pom(wanted));
            var output = scratch.resolve("libraries.txt");
            var command = command(scratch, pom, output);
            var env = new HashMap<>(environment);
            env.putIfAbsent("JAVA_HOME", System.getProperty("java.home"));
            var lines = new ArrayList<String>();
            var result = Processes.run("mvn", command, scratch, null, BuildImporter.TIMEOUT, env, line -> {
                lines.add(line);
                if (line.contains("Download") || line.startsWith("[ERROR]")) {
                    progress.accept(line.startsWith("[INFO] ") ? line.substring(7) : line);
                }
            });
            var libraries = Files.isRegularFile(output) ? MavenOutput.libraries(Files.readString(output)) : List.<Library>of();
            var problems = lines.stream().filter(line -> line.startsWith("[ERROR]")).map(line -> line.substring(7).strip()).toList();
            if (!result.ok() && libraries.isEmpty()) {
                var why = problems.isEmpty() ? BuildImporter.failure(List.of(result.errors().split("\n")), 15) : problems.getFirst();
                throw new IOException("Maven could not resolve the project's libraries: " + why);
            }
            var compile = libraries.stream().map(library -> library.withScope(Library.Scope.COMPILE)).toList();
            return new Resolved(compile, result.ok() ? List.of() : problems);
        } finally {
            delete(scratch);
        }
    }

    List<String> command(Path scratch, Path pom, Path output) {
        var command = new ArrayList<String>();
        command.add(BuildImporter.executable(scratch, "mvnw", "DECAF4J_MVN", "mvn", environment));
        command.addAll(List.of("--batch-mode", "-f", pom.toString()));
        var goals = List.of(
            Maven.PLUGIN + ":sources",
            Maven.PLUGIN + ":list",
            "-DoutputAbsoluteArtifactFilename=true",
            "-DoutputFile=" + output,
            "-DappendOutput=true",
            "-DfailOnMissingClassifierArtifact=false"
        );
        command.addAll(goals);
        return command;
    }

    /**
     * A pom with no code that depends on the artifacts; one resolved without its dependencies excludes them all.
     */
    static String pom(List<MavenLibrary> wanted) {
        var dependencies = new StringBuilder();
        for (var library : wanted) {
            var parts = library.parts();
            dependencies.append("    <dependency>\n");
            dependencies.append("      <groupId>").append(XML.escape(parts.get(0))).append("</groupId>\n");
            dependencies.append("      <artifactId>").append(XML.escape(parts.get(1))).append("</artifactId>\n");
            dependencies.append("      <version>").append(XML.escape(parts.get(2))).append("</version>\n");
            if (parts.size() > 3) {
                dependencies.append("      <classifier>").append(XML.escape(parts.get(3))).append("</classifier>\n");
            }
            if (!library.transitive()) {
                dependencies.append("      <exclusions><exclusion><groupId>*</groupId><artifactId>*</artifactId></exclusion></exclusions>\n");
            }
            dependencies.append("    </dependency>\n");
        }
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- Written by decaf4j to resolve a project's libraries; it is deleted once Maven has run. -->
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>decaf4j.generated</groupId>
              <artifactId>project-libraries</artifactId>
              <version>1</version>
              <packaging>pom</packaging>
              <dependencies>
            %s  </dependencies>
            </project>
            """.formatted(dependencies);
    }

    private static List<String> requests(List<MavenLibrary> wanted) {
        var requests = new ArrayList<String>();
        for (var library : wanted) {
            requests.add(library.transitive() ? library.coordinates() : library.coordinates() + " intransitive");
        }
        return requests;
    }

    private Path cacheFile(List<MavenLibrary> wanted) {
        try {
            var text = String.join("\n", requests(wanted));
            var digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return cache.resolve(HexFormat.of().formatHex(digest, 0, 12) + ".json");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every JDK has SHA-256", e);
        }
    }

    private static void delete(Path folder) {
        try {
            MoreFiles.deleteRecursively(folder, RecursiveDeleteOption.ALLOW_INSECURE);
        } catch (IOException _) {
            // A scratch folder left behind in the cache does no harm.
        }
    }
}
