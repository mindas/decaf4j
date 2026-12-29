package decaf4j.testing;

import java.util.ArrayList;
import java.util.List;

/**
 * What tests to run. A run configuration writes them as text, separated by semicolons: {@code app.ShopTest} a class,
 * {@code app.ShopTest#sells} a method (with its parameter types in parentheses to tell overloads apart),
 * {@code app.*} a package with those below it, and JUnit's unique id, starting with {@code [engine:}, a test by it.
 */
public sealed interface TestSelector {

    /**
     * A class, by the name the JVM gives it ({@code app.ShopTest$Discounts}).
     */
    value record Type(String className) implements TestSelector {

        @Override
        public String text() {
            return className;
        }

        @Override
        public String line() {
            return "class\t" + className;
        }

        @Override
        public String label() {
            return simple(className);
        }
    }

    /**
     * A method, by its class, its name, and its parameter types separated by commas, or null for any.
     */
    value record Method(String className, String name, String parameters) implements TestSelector {

        @Override
        public String text() {
            return className + "#" + name + ((parameters == null) ? "" : "(" + parameters + ")");
        }

        @Override
        public String line() {
            return "method\t" + className + "\t" + name + "\t" + ((parameters == null) ? "*" : parameters);
        }

        @Override
        public String label() {
            return simple(className) + "." + name;
        }
    }

    /**
     * A test by JUnit's unique id.
     */
    value record Id(String id) implements TestSelector {

        @Override
        public String text() {
            return id;
        }

        @Override
        public String line() {
            return "id\t" + id;
        }

        @Override
        public String label() {
            return id.substring(id.lastIndexOf('[') + 1).replace("]", "");
        }
    }

    /**
     * A package and those below it; empty for all there are.
     */
    value record Package(String name) implements TestSelector {

        @Override
        public String text() {
            return name.isEmpty() ? "*" : name + ".*";
        }

        @Override
        public String line() {
            return "package\t" + name;
        }

        @Override
        public String label() {
            return name.isEmpty() ? "all tests" : name;
        }
    }

    /**
     * As a run configuration writes it.
     */
    String text();

    /**
     * As the test runner reads it.
     */
    String line();

    /**
     * What to call it in a menu or a configuration's name.
     */
    String label();

    static String format(List<? extends TestSelector> selectors) {
        return String.join("; ", selectors.stream().map(TestSelector::text).toList());
    }

    static List<TestSelector> parse(String text) {
        var selectors = new ArrayList<TestSelector>();
        for (var part : text.split(";")) {
            var each = part.strip();
            if (!each.isEmpty()) {
                selectors.add(parseOne(each));
            }
        }
        return selectors;
    }

    private static TestSelector parseOne(String text) {
        if (text.startsWith("[")) {
            return new Id(text);
        }
        if (text.equals("*")) {
            return new Package("");
        }
        if (text.endsWith(".*")) {
            return new Package(text.substring(0, text.length() - 2));
        }
        var hash = text.indexOf('#');
        if (hash < 0) {
            return new Type(text);
        }
        var method = text.substring(hash + 1);
        var open = method.indexOf('(');
        if ((open < 0) || !method.endsWith(")")) {
            return new Method(text.substring(0, hash), method, null);
        }
        return new Method(text.substring(0, hash), method.substring(0, open), method.substring(open + 1, method.length() - 1));
    }

    private static String simple(String className) {
        return className.substring(className.lastIndexOf('.') + 1).replace('$', '.');
    }
}
