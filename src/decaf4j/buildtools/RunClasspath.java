package decaf4j.buildtools;

import java.nio.file.Path;
import java.util.List;

/**
 * What a build gives to run a module's classes: the classpath, and the JDK the build tool ran on, which compiled them
 * unless the build names a toolchain of its own; {@code jdk} is null when that is not known.
 */
public value record RunClasspath(List<Path> entries, Jdk jdk) {

    public RunClasspath {
        entries = List.copyOf(entries);
    }
}
