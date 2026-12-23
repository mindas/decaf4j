package decaf4j.profile;

import com.sun.tools.attach.AttachNotSupportedException;
import com.sun.tools.attach.VirtualMachine;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A running JVM of the user's, reached through the JDK's attach API as {@code jcmd} reaches it: no agent is loaded into
 * it, and it needs no flags.
 *
 * @param name     its main class or jar, with its arguments
 * @param started  whether decaf4j started it, itself or through a build tool or a terminal
 */
public value record JavaProcess(long pid, String name, boolean started) {

    /**
     * The attach API's own way to run a jcmd command, which its public part lacks; null when java was started without
     * decaf4j's flags.
     */
    private static final Method EXECUTE = executeMethod();

    private static Method executeMethod() {
        try {
            var type = Class.forName("sun.tools.attach.HotSpotVirtualMachine");
            var exported = type.getModule().isExported(type.getPackageName(), JavaProcess.class.getModule());
            return exported ? type.getMethod("executeJCmd", String.class) : null;
        } catch (ReflectiveOperationException | RuntimeException _) {
            return null;
        }
    }

    /**
     * The JVMs the user runs, those decaf4j started first; decaf4j's own is left out, as a JVM can't attach to itself.
     */
    public static List<JavaProcess> list() {
        var self = ProcessHandle.current();
        var children = self.descendants().map(ProcessHandle::pid).collect(Collectors.toSet());
        return VirtualMachine.list().stream()
            .filter(each -> each.id().matches("\\d+"))
            .map(each -> process(Long.parseLong(each.id()), each.displayName(), children.contains(Long.parseLong(each.id()))))
            .filter(each -> each.pid() != self.pid())
            .sorted(Comparator.comparing(JavaProcess::started).reversed().thenComparing(JavaProcess::pid, Comparator.reverseOrder()))
            .toList();
    }

    private static JavaProcess process(long pid, String name, boolean started) {
        return new JavaProcess(pid, name.isBlank() ? "(unnamed)" : name, started);
    }

    /**
     * The main class or jar's name alone, without its package, folder and arguments.
     */
    public String shortName() {
        var first = name.split(" ", 2)[0];
        if (first.endsWith(".jar")) {
            return first.substring(Math.max(first.lastIndexOf('/'), first.lastIndexOf('\\')) + 1);
        }
        var plain = first.substring(first.lastIndexOf('/') + 1);
        return plain.substring(plain.lastIndexOf('.') + 1);
    }

    /**
     * What its threads are doing now. With {@code locks}, the {@code java.util.concurrent} locks each holds are listed
     * too, for which the JVM looks through its whole heap while the program stands still.
     */
    public ThreadDump threads(boolean locks) throws IOException {
        var options = locks ? " -l" : "";
        var dumps = ThreadDumps.parse(run("Thread.print" + options));
        if (dumps.isEmpty()) {
            throw new IOException("process " + pid + " gave no threads");
        }
        return dumps.getFirst();
    }

    /**
     * Has the JVM write the objects in its heap to {@code file}, which must not exist; the program stands still
     * meanwhile. With {@code live}, garbage is collected first and only what is in use is written.
     */
    public void dumpHeap(Path file, boolean live) throws IOException {
        if (Files.exists(file)) {
            throw new IOException(file + " exists");
        }
        var answer = run("GC.heap_dump " + (live ? "" : "-all ") + "\"" + file.toAbsolutePath() + "\"");
        if (!Files.isRegularFile(file) || !answer.contains("Heap dump file created")) {
            throw new IOException(answer.isBlank() ? "process " + pid + " wrote no heap dump" : answer.strip());
        }
    }

    private String run(String command) throws IOException {
        if (EXECUTE == null) {
            throw new IOException("decaf4j was started without the flags run.sh gives java, which this needs");
        }
        VirtualMachine machine;
        try {
            machine = VirtualMachine.attach(String.valueOf(pid));
        } catch (AttachNotSupportedException e) {
            throw new IOException("cannot attach to process " + pid + ": " + e.getMessage(), e);
        }
        try (var answer = (InputStream) EXECUTE.invoke(machine, command)) {
            return new String(answer.readAllBytes(), StandardCharsets.UTF_8);
        } catch (InvocationTargetException e) {
            throw new IOException(String.valueOf(e.getCause().getMessage()), e.getCause());
        } catch (IllegalAccessException e) {
            throw new IOException(e);
        } finally {
            machine.detach();
        }
    }
}
