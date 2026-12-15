package decaf4j.run;

import com.google.common.net.HostAndPort;

/**
 * A way to run a program from the project, as the user set it up. A {@link Kind#SOURCE_FILE} runs one {@code .java}
 * file as it is, with the JDK's source launcher ({@code java Hello.java}); a {@link Kind#BUILD} compiles the file's
 * Maven or Gradle module and runs a main class on the classpath the build gives it. An {@link Kind#ATTACH} runs
 * nothing: it attaches the debugger to a JVM already running with a debug port open, at {@code debugAddress}.
 *
 * <p>Paths are kept as the user wrote them: {@code file} and {@code workingDirectory} relative to the project folder
 * (or absolute), so a project can move. Arguments, VM options and environment variables are written as on a command
 * line, with quotes around what holds spaces (see {@link Arguments}). A blank field means the default: the main class
 * named by the file, the project folder (or the module's) to run in, and the JDK in {@code JAVA_HOME}, else the one
 * decaf4j runs on.
 */
public value record RunConfiguration(String name,
                                     Kind kind,
                                     String file,
                                     String mainClass,
                                     String programArguments,
                                     String vmOptions,
                                     String workingDirectory,
                                     String environment,
                                     String jdkHome,
                                     String debugAddress) {

    /**
     * Where a JVM started with {@code -agentlib:jdwp=transport=dt_socket,server=y,address=5005} listens for a
     * debugger, as IDEs suggest.
     */
    public static final String DEFAULT_DEBUG_ADDRESS = "localhost:5005";

    /**
     * How a configuration runs its program.
     */
    public enum Kind {
        SOURCE_FILE("Java file"),
        BUILD("Maven/Gradle/sbt module"),
        ATTACH("Attach to a running JVM");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public RunConfiguration {
        name = text(name);
        kind = (kind == null) ? Kind.SOURCE_FILE : kind;
        file = text(file);
        mainClass = text(mainClass);
        programArguments = text(programArguments);
        vmOptions = text(vmOptions);
        workingDirectory = text(workingDirectory);
        environment = text(environment);
        jdkHome = text(jdkHome);
        debugAddress = text(debugAddress);
    }

    /**
     * A configuration that runs a program, with no debugger address.
     */
    public RunConfiguration(String name,
                            Kind kind,
                            String file,
                            String mainClass,
                            String programArguments,
                            String vmOptions,
                            String workingDirectory,
                            String environment,
                            String jdkHome) {
        this(name, kind, file, mainClass, programArguments, vmOptions, workingDirectory, environment, jdkHome, "");
    }

    /**
     * A configuration that runs a file with the defaults for everything else.
     */
    public static RunConfiguration of(String name, Kind kind, String file) {
        return new RunConfiguration(name, kind, file, "", "", "", "", "", "");
    }

    /**
     * A configuration that attaches the debugger to a JVM listening at {@code address} ({@code host:port}, or a port on
     * this machine).
     */
    public static RunConfiguration attachTo(String name, String address) {
        return new RunConfiguration(name, Kind.ATTACH, "", "", "", "", "", "", "", address);
    }

    /**
     * The host an {@link Kind#ATTACH} configuration attaches to: {@code localhost} when the address names only a port.
     */
    public String debugHost() {
        try {
            var host = debugHostAndPort().getHost();
            return host.isEmpty() ? "localhost" : host;
        } catch (IllegalArgumentException _) {
            return "localhost";
        }
    }

    /**
     * The port an {@link Kind#ATTACH} configuration attaches to. Throws when the address has no port number.
     */
    public int debugPort() {
        var address = debugHostAndPort();
        if (!address.hasPort() || (address.getPort() == 0)) {
            throw new IllegalArgumentException("The debugger address needs a port, as in localhost:5005: " + address);
        }
        return address.getPort();
    }

    /**
     * The address an {@link Kind#ATTACH} configuration attaches to, a port alone (as {@code 5005}) being one with no
     * host. Throws {@link IllegalArgumentException} when it is not a host and port.
     */
    private HostAndPort debugHostAndPort() {
        var address = debugAddress.isEmpty() ? DEFAULT_DEBUG_ADDRESS : debugAddress;
        try {
            return HostAndPort.fromString(address.contains(":") ? address : ":" + address);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The debugger address needs a port, as in localhost:5005: " + address, e);
        }
    }

    public RunConfiguration withName(String newName) {
        return new RunConfiguration(
            newName,
            kind,
            file,
            mainClass,
            programArguments,
            vmOptions,
            workingDirectory,
            environment,
            jdkHome,
            debugAddress
        );
    }

    public RunConfiguration withVmOptions(String newVmOptions) {
        return new RunConfiguration(
            name,
            kind,
            file,
            mainClass,
            programArguments,
            newVmOptions,
            workingDirectory,
            environment,
            jdkHome,
            debugAddress
        );
    }

    private static String text(String value) {
        return (value == null) ? "" : value.strip();
    }
}
