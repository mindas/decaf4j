package decaf4j.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Arguments written on one line as on a command line, split without a shell: spaces separate them, double or single
 * quotes keep spaces in one, and a backslash keeps the next quote, backslash or space as it is. Nothing else is
 * expanded, so {@code $HOME} and {@code *} reach the program as written.
 */
public final class Arguments {

    private Arguments() {
    }

    /**
     * Splits a line into arguments. An unclosed quote runs to the end of the line.
     */
    public static List<String> split(String line) {
        var arguments = new ArrayList<String>();
        var current = new StringBuilder();
        var inArgument = false;
        var quote = (char) 0;
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            var escaped = (c == '\\') && (i + 1 < line.length()) && isEscapable(line.charAt(i + 1), quote);
            if (escaped) {
                current.append(line.charAt(++i));
                inArgument = true;
            } else if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if ((c == '"') || (c == '\'')) {
                quote = c;
                inArgument = true;
            } else if (Character.isWhitespace(c)) {
                if (inArgument) {
                    arguments.add(current.toString());
                    current.setLength(0);
                    inArgument = false;
                }
            } else {
                current.append(c);
                inArgument = true;
            }
        }
        if (inArgument) {
            arguments.add(current.toString());
        }
        return arguments;
    }

    /**
     * Environment variables written as {@code NAME=value} arguments, in order. Throws when one has no name.
     */
    public static Map<String, String> environment(String line) {
        var variables = new LinkedHashMap<String, String>();
        for (var argument : split(line)) {
            var equals = argument.indexOf('=');
            if (equals <= 0) {
                throw new IllegalArgumentException("An environment variable is written NAME=value, not " + argument);
            }
            variables.put(argument.substring(0, equals), argument.substring(equals + 1));
        }
        return variables;
    }

    /**
     * Writes arguments on one line so that {@link #split} gives them back, quoting those that need it.
     */
    public static String join(List<String> arguments) {
        var line = new StringBuilder();
        for (var argument : arguments) {
            if (!line.isEmpty()) {
                line.append(' ');
            }
            line.append(quote(argument));
        }
        return line.toString();
    }

    static String quote(String argument) {
        if (!argument.isEmpty() && argument.chars().noneMatch(c -> Character.isWhitespace(c) || (c == '"') || (c == '\'') || (c == '\\'))) {
            return argument;
        }
        var quoted = new StringBuilder("\"");
        for (var i = 0; i < argument.length(); i++) {
            var c = argument.charAt(i);
            if ((c == '"') || (c == '\\')) {
                quoted.append('\\');
            }
            quoted.append(c);
        }
        return quoted.append('"').toString();
    }

    /**
     * Whether a backslash before {@code next} keeps it as it is: inside double quotes only a quote or a backslash, inside
     * single quotes nothing, and outside quotes also a space or a single quote.
     */
    private static boolean isEscapable(char next, char quote) {
        if (quote == '\'') {
            return false;
        }
        if (quote == '"') {
            return (next == '"') || (next == '\\');
        }
        return (next == '"') || (next == '\'') || (next == '\\') || Character.isWhitespace(next);
    }
}
