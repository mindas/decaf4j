package decaf4j.flight;

import java.util.ArrayList;
import java.util.List;

/**
 * A JVM that runs on a server.
 *
 * @param started    when it started, in the server's clock ticks: with {@code pid}, it tells one process from another
 * @param ids        the numbers of the user and group that run it, as {@code 1000:1000}, and {@code user} its name
 * @param innerPid   its number in its container; {@code pid} when it is in none
 * @param container  the id of the container it is in, or blank, and {@code containerName} its name where docker tells it
 * @param program    its main class or jar. Its arguments are left out, as they may have passwords in them.
 */
public value record RemoteJvm(long pid,
                              String started,
                              String ids,
                              String user,
                              long innerPid,
                              String container,
                              String containerName,
                              Reach reach,
                              String program) {

    /**
     * How it can be asked: as a process of the user logged in, or of root's; through {@code docker exec}; or not.
     */
    public enum Reach {
        DIRECT,
        DOCKER,
        NONE
    }

    private static final int FIELDS = 10;

    /**
     * What separates a program's arguments where the script lists them.
     */
    private static final String SEPARATOR = "\u001f";

    /**
     * Options of {@code java} followed by a value of their own.
     */
    private static final List<String> WITH_VALUE = List.of(
        "-cp",
        "-classpath",
        "--class-path",
        "-p",
        "--module-path",
        "--upgrade-module-path",
        "--add-modules",
        "--add-exports",
        "--add-opens",
        "--add-reads",
        "--patch-module",
        "--limit-modules",
        "--enable-native-access",
        "--source"
    );

    /**
     * The JVMs {@code remote.sh} listed; lines that are not its are left out, such as what a server says at a login.
     */
    static List<RemoteJvm> parse(String listing) {
        var found = new ArrayList<RemoteJvm>();
        for (var line : listing.lines().toList()) {
            var fields = line.split("\t", FIELDS);
            if ((fields.length == FIELDS) && fields[0].equals("jvm") && fields[1].matches("\\d+") && fields[5].matches("\\d+")) {
                found.add(new RemoteJvm(
                    Long.parseLong(fields[1]),
                    fields[2],
                    fields[3],
                    fields[4],
                    Long.parseLong(fields[5]),
                    fields[6],
                    fields[7],
                    reach(fields[8]),
                    program(List.of(fields[9].split(SEPARATOR)))
                ));
            }
        }
        return found;
    }

    private static Reach reach(String word) {
        return switch (word) {
            case "direct" -> Reach.DIRECT;
            case "docker" -> Reach.DOCKER;
            default -> Reach.NONE;
        };
    }

    /**
     * The main class, module or jar in a command line of {@code java}.
     */
    static String program(List<String> arguments) {
        for (var i = 1; i < arguments.size(); i++) {
            var argument = arguments.get(i);
            if (argument.equals("-jar") || argument.equals("-m") || argument.equals("--module")) {
                return (i + 1 < arguments.size()) ? fileName(arguments.get(i + 1)) : "java";
            }
            if (WITH_VALUE.contains(argument)) {
                i++;
            } else if (!argument.startsWith("-") && !argument.startsWith("@") && !argument.isBlank()) {
                return argument.endsWith(".java") ? fileName(argument) : argument;
            }
        }
        return "java";
    }

    private static String fileName(String path) {
        return path.endsWith(".jar") || path.endsWith(".java") ? path.substring(path.lastIndexOf('/') + 1) : path;
    }

    public boolean isContained() {
        return !container.isEmpty();
    }

    /**
     * The program's name without its package.
     */
    public String shortName() {
        if (program.endsWith(".jar") || program.endsWith(".java")) {
            return program;
        }
        return program.substring(Math.max(program.lastIndexOf('.'), program.lastIndexOf('/')) + 1);
    }

    /**
     * The container's name, or the start of its id as docker shows it; blank for a process in none.
     */
    public String containerLabel() {
        if (!containerName.isEmpty()) {
            return containerName;
        }
        return container.substring(0, Math.min(12, container.length()));
    }
}
