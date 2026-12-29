package decaf4j.run;

import decaf4j.buildtools.BuildTool;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a {@code .java} file says about how to run it: the class it declares, the Maven, Gradle or sbt module it
 * belongs to, and whether it is a test source.
 */
public final class JavaFiles {

    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|//[^\\n]*", Pattern.DOTALL);
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\p{javaJavaIdentifierPart}.]+)\\s*;", Pattern.MULTILINE);

    /**
     * The folders builds write to.
     */
    private static final Set<String> BUILT = Set.of("target", "build", "out", "node_modules");

    private JavaFiles() {
    }

    /**
     * The class a file declares, named the way {@code java} takes it: its package and the file's name.
     */
    public static String mainClass(Path file) throws IOException {
        return mainClass(Files.readString(file), file.getFileName().toString());
    }

    static String mainClass(String source, String fileName) {
        var simple = fileName.endsWith(".java") ? fileName.substring(0, fileName.length() - ".java".length()) : fileName;
        var packageName = packageName(source);
        return packageName.isEmpty() ? simple : packageName + "." + simple;
    }

    /**
     * The package a file declares, or an empty text for the unnamed package. Throws when the file cannot be read.
     */
    public static String packageName(Path file) throws IOException {
        return packageName(Files.readString(file));
    }

    static String packageName(String source) {
        var matcher = PACKAGE.matcher(COMMENTS.matcher(source).replaceAll(" "));
        return matcher.find() ? matcher.group(1) : "";
    }

    /**
     * The folder of the module a file belongs to: the nearest folder above it, up to the project folder, with a Maven,
     * Gradle or sbt build file, or, in an sbt build, with a {@code src/main} or {@code src/test} folder, as an sbt
     * project is usually declared in the root's build.sbt and has no build file of its own; null when there is none.
     */
    public static Path module(Path root, Path file) {
        var normalRoot = root.toAbsolutePath().normalize();
        var sbt = BuildTool.of(normalRoot) == BuildTool.SBT;
        for (var folder = file.toAbsolutePath().normalize().getParent(); folder != null; folder = folder.getParent()) {
            if (!folder.startsWith(normalRoot)) {
                return null;
            }
            var sbtProject = sbt &&
                (Files.isDirectory(folder.resolve("src/main")) || Files.isDirectory(folder.resolve("src/test")) || isPlay(folder));
            if ((BuildTool.of(folder) != null) || sbtProject) {
                return folder;
            }
        }
        return null;
    }

    /**
     * Whether a file is one of a module's sources, under its {@code src} folder, which the build compiles.
     */
    public static boolean isModuleSource(Path module, Path file) {
        return file.toAbsolutePath().normalize().startsWith(module.resolve("src"));
    }

    /**
     * Whether a folder is laid out as a Play application, with its code in {@code app} and its settings in {@code conf}.
     */
    private static boolean isPlay(Path folder) {
        return Files.isDirectory(folder.resolve("app")) && Files.isDirectory(folder.resolve("conf"));
    }

    /**
     * Whether a file is a test source of its module, so it runs with the test classpath; see {@link #testSourceSet}.
     */
    public static boolean isTest(Path module, Path file) {
        return testSourceSet(module, file) != null;
    }

    /**
     * The source set a test source, or a folder of them, is in: the folder's name under the module's {@code src}, such as
     * {@code test} or a Gradle build's {@code integrationTest}, or {@code test} for a file in the {@code test} folder of
     * the module itself, where Play keeps its tests. Null when it is no test source.
     */
    public static String testSourceSet(Path module, Path file) {
        var normal = file.toAbsolutePath().normalize();
        var normalModule = module.toAbsolutePath().normalize();
        if (!normal.startsWith(normalModule) || normal.equals(normalModule)) {
            return null;
        }
        var below = normalModule.relativize(normal);
        if (below.startsWith("test")) {
            return "test";
        }
        if (!below.startsWith("src") || (below.getNameCount() < 2)) {
            return null;
        }
        var set = below.getName(1).toString();
        return set.toLowerCase(Locale.ROOT).contains("test") ? set : null;
    }

    /**
     * The folder the packages of a source file start in: its own, less its package's folders. Throws when the file cannot
     * be read.
     */
    public static Path sourceRoot(Path file) throws IOException {
        var folder = file.toAbsolutePath().normalize().getParent();
        var packageName = packageName(file);
        if (packageName.isEmpty()) {
            return folder;
        }
        var packagePath = Path.of(packageName.replace('.', '/'));
        if (!folder.endsWith(packagePath)) {
            return folder;
        }
        for (var i = 0; i < packagePath.getNameCount(); i++) {
            folder = folder.getParent();
        }
        return folder;
    }

    /**
     * The Java files in a folder and below it, leaving out hidden folders and those builds write to.
     */
    public static List<Path> below(Path folder) throws IOException {
        var found = new ArrayList<Path>();
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path each, BasicFileAttributes attributes) {
                var name = String.valueOf(each.getFileName());
                var skipped = !each.equals(folder) && (name.startsWith(".") || BUILT.contains(name));
                return skipped ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.toString().endsWith(".java")) {
                    found.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        found.sort(null);
        return found;
    }

    /**
     * The Java files in some folders and below them that changed since a time, in milliseconds since 1970.
     */
    public static List<Path> changedSince(List<Path> folders, long time) throws IOException {
        var found = new LinkedHashSet<Path>();
        for (var folder : folders) {
            if (!Files.isDirectory(folder)) {
                continue;
            }
            for (var file : below(folder)) {
                var name = file.getFileName().toString();
                var isClass = !name.equals("package-info.java") && !name.equals("module-info.java");
                if (isClass && (Files.getLastModifiedTime(file).toMillis() >= time)) {
                    found.add(file.toAbsolutePath().normalize());
                }
            }
        }
        return List.copyOf(found);
    }

    /**
     * A path as a configuration keeps it: relative to the project folder when it is inside, with forward slashes.
     */
    public static String relative(Path root, Path path) {
        var normalRoot = root.toAbsolutePath().normalize();
        var normal = path.toAbsolutePath().normalize();
        return normal.startsWith(normalRoot) ? normalRoot.relativize(normal).toString().replace('\\', '/') : normal.toString();
    }

    /**
     * A path a configuration keeps, made absolute against the project folder.
     */
    public static Path resolve(Path root, String path) {
        return root.toAbsolutePath().normalize().resolve(path).normalize();
    }
}
