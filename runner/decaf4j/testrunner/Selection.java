package decaf4j.testrunner;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What decaf4j asked to run, read from the file it wrote: a line for each, its kind and its fields separated by tabs.
 * {@code class} names a class, {@code method} a class, a method and its parameter types ({@code *} for any), {@code id}
 * a test by JUnit's unique id, {@code package} a package with those below it, and {@code root} a folder of classes.
 */
final class Selection {

    /**
     * A method asked for: its class, its name, and its parameter types separated by commas, or null for any. The name may
     * be a JUnit 4 parameterized test's, with its index in brackets.
     */
    static final class MethodChoice {

        final Class<?> type;
        final String name;
        final String parameters;

        private MethodChoice(Class<?> type, String name, String parameters) {
            this.type = type;
            this.name = name;
            this.parameters = parameters;
        }

        /**
         * The methods of the class, its own and inherited, that the choice names.
         */
        List<Method> methods() {
            int bracket = name.indexOf('[');
            String plain = (bracket < 0) ? name : name.substring(0, bracket);
            List<Method> found = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (Class<?> each = type; (each != null) && (each != Object.class); each = each.getSuperclass()) {
                addMethods(each, plain, seen, found);
                for (Class<?> parent : each.getInterfaces()) {
                    addMethods(parent, plain, seen, found);
                }
            }
            return found;
        }

        private void addMethods(Class<?> from, String plain, Set<String> seen, List<Method> found) {
            for (Method method : from.getDeclaredMethods()) {
                boolean named = method.getName().equals(plain) && !method.isSynthetic() && !method.isBridge();
                if (named && takes(method) && seen.add(types(method, true))) {
                    found.add(method);
                }
            }
        }

        private boolean takes(Method method) {
            if (parameters == null) {
                return true;
            }
            String wanted = parameters.replace(" ", "");
            return wanted.equals(types(method, true)) || wanted.equals(types(method, false));
        }

        private static String types(Method method, boolean qualified) {
            StringBuilder types = new StringBuilder();
            for (Class<?> each : method.getParameterTypes()) {
                String name = each.getCanonicalName();
                if (name == null) {
                    name = each.getName();
                }
                types.append((types.length() == 0) ? "" : ",");
                types.append(qualified ? name : name.substring(name.lastIndexOf('.') + 1));
            }
            return types.toString();
        }
    }

    final List<Class<?>> classes = new ArrayList<>();
    final List<MethodChoice> methods = new ArrayList<>();
    final List<String> ids = new ArrayList<>();
    final List<String> packages = new ArrayList<>();
    final Set<Path> roots = new LinkedHashSet<>();

    /**
     * What could not be found, to tell the user.
     */
    final List<String> problems = new ArrayList<>();

    static Selection read(Path file) throws IOException {
        Selection selection = new Selection();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] fields = line.split("\t", -1);
            switch (fields[0]) {
                case "class":
                    Class<?> type = selection.load(fields[1]);
                    if (type != null) {
                        selection.classes.add(type);
                    }
                    break;
                case "method":
                    Class<?> owner = selection.load(fields[1]);
                    if (owner != null) {
                        selection.methods.add(new MethodChoice(owner, fields[2], fields[3].equals("*") ? null : fields[3]));
                    }
                    break;
                case "id":
                    selection.ids.add(fields[1]);
                    break;
                case "package":
                    selection.packages.add(fields[1]);
                    break;
                case "root":
                    selection.roots.add(Paths.get(fields[1]));
                    break;
                default:
                    break;
            }
        }
        return selection;
    }

    private Class<?> load(String name) {
        try {
            return Class.forName(name, false, Selection.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            problems.add("No class " + name + " on the tests' classpath");
        } catch (LinkageError e) {
            problems.add("Class " + name + " cannot be loaded: " + e);
        }
        return null;
    }

    /**
     * The classes of the packages and folders asked for that are JUnit 3 or 4 tests, found by going through the folders'
     * class files.
     */
    List<Class<?>> scanForJUnit4() throws IOException {
        List<Class<?>> found = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            List<String> names = new ArrayList<>();
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String path = root.relativize(file).toString().replace('\\', '/');
                    if (path.endsWith(".class") && !path.endsWith("-info.class")) {
                        names.add(path.substring(0, path.length() - ".class".length()).replace('/', '.'));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            names.sort(null);
            for (String name : names) {
                if (isWanted(name)) {
                    addJUnit4(name, found);
                }
            }
        }
        return found;
    }

    private boolean isWanted(String name) {
        if (packages.isEmpty()) {
            return true;
        }
        for (String each : packages) {
            if (each.isEmpty() || name.startsWith(each + ".")) {
                return true;
            }
        }
        return false;
    }

    private static void addJUnit4(String name, List<Class<?>> found) {
        try {
            Class<?> type = Class.forName(name, false, Selection.class.getClassLoader());
            if (isJUnit4(type)) {
                found.add(type);
            }
        } catch (ClassNotFoundException | LinkageError e) {
            // A class that needs one that is not there is no test that could run.
        }
    }

    /**
     * Whether a class is a JUnit 3 or 4 test that can run: not abstract, and with a test method, a runner, or
     * {@code TestCase} above it.
     */
    static boolean isJUnit4(Class<?> type) {
        boolean inner = (type.getEnclosingClass() != null) && !Modifier.isStatic(type.getModifiers());
        if (Modifier.isAbstract(type.getModifiers()) || !Modifier.isPublic(type.getModifiers()) || inner) {
            return false;
        }
        try {
            for (Class<?> each = type; (each != null) && (each != Object.class); each = each.getSuperclass()) {
                if (each.getName().equals("junit.framework.TestCase") || has(each.getDeclaredAnnotations(), "org.junit.runner.RunWith")) {
                    return true;
                }
                for (Method method : each.getDeclaredMethods()) {
                    if (has(method.getDeclaredAnnotations(), "org.junit.Test")) {
                        return true;
                    }
                }
            }
        } catch (LinkageError e) {
            return false;
        }
        return false;
    }

    private static boolean has(Annotation[] annotations, String name) {
        for (Annotation each : annotations) {
            if (each.annotationType().getName().equals(name)) {
                return true;
            }
        }
        return false;
    }
}
