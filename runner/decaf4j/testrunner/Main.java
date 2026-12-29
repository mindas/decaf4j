package decaf4j.testrunner;

import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Paths;

/**
 * Runs tests in a JVM of their own and tells decaf4j how they go. Its arguments are the port decaf4j listens on, on this
 * machine only, the token that shows decaf4j whom it speaks to, and the file that says what to run. It ends with 0 when
 * all passed, 1 when a test failed, and 2 when none could run.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), Integer.parseInt(args[0]));
        Reporter reporter = new Reporter(socket.getOutputStream());
        boolean platform = isThere("org.junit.platform.launcher.core.LauncherFactory");
        boolean junit4 = isThere("org.junit.runner.JUnitCore");
        reporter.hello(args[1], platform ? "JUnit Platform" : "JUnit 4");
        reporter.takeOutput();
        int exit = 2;
        try {
            Selection selection = Selection.read(Paths.get(args[2]));
            if (!platform && !junit4) {
                selection.problems.add("There is no JUnit on the tests' classpath");
            }
            // The vintage engine runs JUnit 4 tests on the platform; without it, JUnit 4 runs them itself.
            boolean apart = junit4 && !isThere("org.junit.vintage.engine.VintageTestEngine");
            if (platform) {
                new PlatformTests(reporter, apart).run(selection);
            }
            if (junit4 && (!platform || apart)) {
                new JUnit4Tests(reporter).run(selection, platform);
            }
            for (String problem : selection.problems) {
                reporter.send("problem", "text", problem);
            }
            if (reporter.failures() > 0) {
                exit = 1;
            } else if (reporter.finished() > 0) {
                exit = 0;
            }
        } catch (Throwable e) {
            reporter.send("problem", "text", Reporter.trace(e));
        }
        reporter.send("done");
        // Threads the tests left running would keep the JVM alive.
        System.exit(exit);
    }

    private static boolean isThere(String name) {
        try {
            Class.forName(name, false, Main.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
