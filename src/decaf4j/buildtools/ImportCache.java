package decaf4j.buildtools;

import decaf4j.models.CacheFolder;
import decaf4j.models.Library;
import decaf4j.models.ProjectFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Set;

/**
 * Remembers each project's last import, outside the project, in {@code <cache>/projects/}: reopening a project shows
 * its libraries at once, and the build tool runs again only when a build file changed. A remembered import also means
 * the user agreed to running the project's build.
 */
public final class ImportCache {

    private static final String HEADER = "decaf4j-import 1";
    private static final int MAX_DEPTH = 8;

    /**
     * A remembered import, and the fingerprint of the build files it was made from.
     */
    public value record Entry(Imported imported, String fingerprint) {
    }

    private final Path folder;

    public ImportCache(Path folder) {
        this.folder = folder;
    }

    public static ImportCache standard() {
        return new ImportCache(CacheFolder.of("projects"));
    }

    /**
     * The last import of the project in {@code root}, or null when there is none or it cannot be read.
     */
    public Entry load(Path root) {
        var file = fileFor(root);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            var lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !lines.getFirst().equals(HEADER)) {
                return null;
            }
            BuildTool tool = null;
            var fingerprint = "";
            var libraries = new ArrayList<Library>();
            var problems = new ArrayList<String>();
            for (var line : lines.subList(1, lines.size())) {
                var fields = line.split("\t", -1);
                switch (fields[0]) {
                    case "tool" -> tool = BuildTool.valueOf(fields[1]);
                    case "fingerprint" -> fingerprint = fields[1];
                    case "problem" -> problems.add(fields[1]);
                    case "library" -> libraries.add(library(fields));
                    default -> {
                        // A line from a newer decaf4j: skip it.
                    }
                }
            }
            return (tool == null) ? null : new Entry(new Imported(tool, libraries, problems), fingerprint);
        } catch (IOException | RuntimeException _) {
            return null;
        }
    }

    public void save(Path root, Entry entry) throws IOException {
        var lines = new ArrayList<String>();
        lines.add(HEADER);
        lines.add("root\t" + root);
        lines.add("tool\t" + entry.imported().tool().name());
        lines.add("fingerprint\t" + entry.fingerprint());
        for (var problem : entry.imported().problems()) {
            lines.add("problem\t" + problem.replaceAll("[\t\r\n]+", " "));
        }
        for (var library : entry.imported().libraries()) {
            var line = String.join(
                "\t",
                "library",
                library.group(),
                library.artifact(),
                library.version(),
                (library.classifier() == null) ? "" : library.classifier(),
                library.scope().name(),
                library.jar().toString(),
                library.hasSources() ? library.sources().toString() : ""
            );
            lines.add(line);
        }
        Files.createDirectories(folder);
        var file = fileFor(root);
        var temporary = Files.createTempFile(folder, "import", ".tmp");
        Files.write(temporary, lines, StandardCharsets.UTF_8);
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * A digest of every build file under {@code root} (pom.xml, *.gradle, *.gradle.kts, gradle.properties, version
     * catalogs, the wrapper's properties): their paths, sizes and modification times. It changes when one is edited,
     * added or removed.
     */
    public static String fingerprint(Path root) throws IOException {
        var files = new ArrayList<String>();
        Files.walkFileTree(root, Set.of(), MAX_DEPTH, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                var gradleFolder = (dir.getFileName() != null) && dir.getFileName().toString().equals("gradle");
                if (!dir.equals(root) && ProjectFiles.isIgnored(dir) && !gradleFolder) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (BuildTool.isBuildFile(file)) {
                    files.add(root.relativize(file) + "\t" + attributes.size() + "\t" + attributes.lastModifiedTime().toMillis());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        return sha256(String.join("\n", files));
    }

    private static Library library(String[] fields) {
        return new Library(
            fields[1],
            fields[2],
            fields[3],
            fields[4].isEmpty() ? null : fields[4],
            Library.Scope.valueOf(fields[5]),
            Path.of(fields[6]),
            fields[7].isEmpty() ? null : Path.of(fields[7])
        );
    }

    private Path fileFor(Path root) {
        return folder.resolve(sha256(root.toAbsolutePath().normalize().toString()).substring(0, 32) + ".tsv");
    }

    private static String sha256(String text) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
