package decaf4j.run;

import decaf4j.buildtools.BuildTool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * What a {@code .java} file says about how to run it: the class it declares, the Maven, Gradle or sbt module it
 * belongs to, and whether it is a test source.
 */
public final class JavaFiles {

    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|//[^\\n]*", Pattern.DOTALL);
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\p{javaJavaIdentifierPart}.]+)\\s*;", Pattern.MULTILINE);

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
            var sbtProject = sbt && (Files.isDirectory(folder.resolve("src/main")) || Files.isDirectory(folder.resolve("src/test")));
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
     * Whether a file is a test source of its module, under {@code src/test}, so it runs with the test classpath.
     */
    public static boolean isTest(Path module, Path file) {
        return file.toAbsolutePath().normalize().startsWith(module.resolve("src").resolve("test"));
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
