package decaf4j.analysis;

import decaf4j.models.ProjectFiles;
import decaf4j.models.ProjectFolder;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import javax.lang.model.SourceVersion;
import javax.tools.ToolProvider;

/**
 * What javac needs to analyse a project's Java files: the folders its packages start in (its source roots), the jars of
 * its libraries, and the Java release it is written for, with preview features or not; and the folder of the project's
 * {@link Signatures}, or null for none.
 */
public value record JavaSetup(List<Path> sourceRoots, List<Path> classpath, int release, boolean preview, Path signatures) {

    /**
     * A Java version's feature number: {@code 21.0.2}, {@code 25}, or the old form {@code 1.8.0_402}.
     */
    private static final Pattern FEATURE = Pattern.compile("(\\d+)(?:\\.(\\d+))?");

    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

    /**
     * As many errors or warnings as javac can count, to give for its limits.
     */
    private static final String UNLIMITED = Integer.toString(Integer.MAX_VALUE);

    public JavaSetup {
        sourceRoots = List.copyOf(sourceRoots);
        classpath = List.copyOf(classpath);
    }

    /**
     * A setup without signatures.
     */
    public JavaSetup(List<Path> sourceRoots, List<Path> classpath, int release, boolean preview) {
        this(sourceRoots, classpath, release, preview, null);
    }

    /**
     * The same setup with its signatures kept in {@code folder}.
     */
    public JavaSetup withSignatures(Path folder) {
        return new JavaSetup(sourceRoots, classpath, release, preview, folder);
    }

    /**
     * The options javac is given: the release, preview features, no annotation processing (which would run the
     * project's processors in decaf4j), no limit on errors and warnings (javac stops reporting after 100 of each,
     * counting those in the other source files it reads, which decaf4j leaves out, so a file's own could go unseen),
     * and {@code -parameters}, without which javac reads no parameter names from class files, the signatures' included.
     * Which warnings javac gives is the project's choice of {@link Inspection}s, added when a file is analysed for them.
     */
    public List<String> options() {
        var options = new ArrayList<>(List.of("-proc:none", "-implicit:none"));
        options.addAll(List.of("-Xmaxerrs", UNLIMITED, "-Xmaxwarns", UNLIMITED));
        options.add("-parameters");
        options.add("--release");
        options.add(Integer.toString(release));
        if (preview) {
            options.add("--enable-preview");
        }
        return options;
    }

    /**
     * The release to analyse a project's files for: its language level's ({@code languageRelease}, 0 when it sets
     * none), else its JDK's feature version (from {@code jdkVersion}, empty when it names none), else the running JDK's;
     * kept within the releases the running javac supports.
     */
    public static int release(int languageRelease, String jdkVersion) {
        var running = Runtime.version().feature();
        var release = running;
        if (languageRelease > 0) {
            release = languageRelease;
        } else {
            var matcher = FEATURE.matcher((jdkVersion == null) ? "" : jdkVersion);
            if (matcher.lookingAt()) {
                release = Integer.parseInt(matcher.group(1));
                if ((release == 1) && (matcher.group(2) != null)) {
                    release = Integer.parseInt(matcher.group(2));
                }
            }
        }
        return Math.clamp(release, oldestRelease(), running);
    }

    private static int oldestRelease() {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return 8;
        }
        var oldest = Runtime.version().feature();
        for (var version : compiler.getSourceVersions()) {
            if (version.compareTo(SourceVersion.RELEASE_8) >= 0) {
                oldest = Math.min(oldest, version.ordinal());
            }
        }
        return oldest;
    }

    /**
     * The same setup with another source root, for a file outside those found.
     */
    public JavaSetup withRoot(Path root) {
        var roots = new ArrayList<>(sourceRoots);
        roots.add(root);
        return new JavaSetup(roots, classpath, release, preview, signatures);
    }

    /**
     * The source roots of a project: for each folder with Java files, the folder its first file's package starts in.
     * Folders the project tree leaves out (build output, tool folders) and {@code .decaf4j} are skipped.
     */
    public static List<Path> sourceRoots(Path project, BooleanSupplier cancelled) throws IOException {
        var roots = new LinkedHashSet<Path>();
        Files.walkFileTree(project, new SimpleFileVisitor<>() {

            private final LinkedHashSet<Path> seen = new LinkedHashSet<>();

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                if (cancelled.getAsBoolean()) {
                    return FileVisitResult.TERMINATE;
                }
                return skipped(project, dir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (isJava(file) && seen.add(file.getParent())) {
                    try {
                        roots.add(sourceRoot(file, Files.readString(file)));
                    } catch (IOException | RuntimeException _) {
                        // Unreadable: its folder gives no root.
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return List.copyOf(roots);
    }

    /**
     * The Java files under the source roots, each once.
     */
    public static List<Path> javaFiles(List<Path> roots, BooleanSupplier cancelled) throws IOException {
        var files = new LinkedHashSet<Path>();
        for (var root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    if (cancelled.getAsBoolean()) {
                        return FileVisitResult.TERMINATE;
                    }
                    return skipped(root, dir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (isJava(file)) {
                        files.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        return List.copyOf(files);
    }

    /**
     * The folder a Java file's package starts in: its folder, less the package's folders when it is in them.
     */
    public static Path sourceRoot(Path file, CharSequence text) {
        var folder = file.toAbsolutePath().normalize().getParent();
        var matcher = PACKAGE.matcher(text);
        if (!matcher.find()) {
            return folder;
        }
        var root = folder;
        var parts = matcher.group(1).split("\\.");
        for (var i = parts.length - 1; i >= 0; i--) {
            if ((root == null) || (root.getFileName() == null) || !root.getFileName().toString().equals(parts[i])) {
                return folder;
            }
            root = root.getParent();
        }
        return (root == null) ? folder : root;
    }

    public static boolean isJava(Path file) {
        var name = file.getFileName();
        return (name != null) && name.toString().endsWith(".java");
    }

    private static boolean skipped(Path top, Path dir) {
        if (dir.equals(top)) {
            return false;
        }
        return ProjectFiles.isIgnored(dir) || dir.getFileName().toString().equals(ProjectFolder.NAME);
    }
}
